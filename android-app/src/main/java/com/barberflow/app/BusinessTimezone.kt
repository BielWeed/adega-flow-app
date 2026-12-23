package com.barberflow.app

import androidx.room.withTransaction
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.instalacao.resolveBrazilTimezoneOptionId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

/** Salva o fuso horário da adega em `bot_settings`. É o fuso que vale para "hoje" e para o dia do caixa. */
suspend fun saveBusinessTimezone(db: AppDatabase, newZone: ZoneId) = db.withTransaction {
    val dao = db.dao()
    val current = dao.settingsValue() ?: BotSettingsEntity()
    dao.saveSettings(current.copy(timezone = newZone.id))
}

/**
 * Em aparelho novo (sem linha em `bot_settings` e sem dados locais), grava o fuso do celular
 * dentre as opções da tela de Funcionamento. Roda fora da thread principal, numa única transação
 * e sob a trava de manutenção para nunca concorrer com restauração ou exclusão.
 */
internal suspend fun initializeStoreTimezoneIfEmpty(
    db: AppDatabase,
    deviceZone: ZoneId = ZoneId.systemDefault(),
    now: Instant = Instant.now(),
): String? = withContext(Dispatchers.IO) {
    val candidate = resolveBrazilTimezoneOptionId(deviceZone, now) ?: return@withContext null
    DataMaintenanceLock.withProcessingIfIdle {
        db.withTransaction {
            val dao = db.dao()
            if (dao.settingsValue() != null) return@withTransaction null
            if (dao.hasAnyBusinessData() != 0) return@withTransaction null
            dao.saveSettings(BotSettingsEntity(paused = true, timezone = candidate))
            candidate
        }
    }
}
