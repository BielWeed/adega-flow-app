package com.barberflow.app.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Migrações do banco `adega-flow.db`. Regras: toda migração é ADITIVA (não apaga tabela, coluna nem linha), roda
 * dentro da transação que o Room abre para a atualização do banco (tudo ou nada) e pode rodar de novo sem erro.
 * Sem `fallbackToDestructiveMigration`: um caminho que falte derruba a abertura em vez de apagar a loja do cliente.
 */
object AppMigrations {
    /**
     * 1 -> 2: "Taxa para o resto da cidade" (`store_settings.cityDeliveryFeeCents`, centavos). `NULL` = em branco
     * (a loja só atende os bairros da lista, igual a antes); `0` é entrega grátis. As linhas que já existem ficam
     * como estão e passam a ler o campo novo como `NULL`.
     */
    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            addColumnIfMissing(db, "store_settings", "cityDeliveryFeeCents", "INTEGER")
        }
    }

    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2)

    private fun addColumnIfMissing(db: SupportSQLiteDatabase, table: String, column: String, type: String) {
        val exists = db.query("PRAGMA table_info(`$table`)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            var found = false
            while (!found) {
                if (!cursor.moveToNext()) break
                found = cursor.getString(nameIndex) == column
            }
            found
        }
        if (!exists) db.execSQL("ALTER TABLE `$table` ADD COLUMN `$column` $type")
    }
}
