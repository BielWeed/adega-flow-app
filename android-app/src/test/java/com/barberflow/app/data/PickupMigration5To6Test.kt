package com.barberflow.app.data

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.LocalDataTransfer
import com.barberflow.app.adega.data.RoomStoreRepository
import com.barberflow.app.adega.domain.Neighborhood
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Banco 5 -> 6: `neighborhoods.isPickup`. O banco de "antes" sai do `5.json` SELADO (o que está no aparelho do cliente). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PickupMigration5To6Test {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val name = "migration-pickup-5-6.db"

    private fun schemaFile(version: Int): File {
        val relative = "schemas/com.barberflow.app.data.AppDatabase/$version.json"
        return File(relative).takeIf { it.isFile } ?: File("android-app/$relative")
    }

    @Before fun setUp() { context.deleteDatabase(name) }

    @After fun tearDown() { context.deleteDatabase(name) }

    private fun createVersion5(): SupportSQLiteOpenHelper {
        val schema = JSONObject(schemaFile(5).readText(Charsets.UTF_8)).getJSONObject("database")
        assertEquals(5, schema.getInt("version"))
        val statements = ArrayList<String>()
        val entities = schema.getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            val table = entity.getString("tableName")
            statements += entity.getString("createSql").replace("\${TABLE_NAME}", table)
            val indices = entity.optJSONArray("indices") ?: continue
            for (j in 0 until indices.length()) {
                statements += indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table)
            }
        }
        val setup = schema.getJSONArray("setupQueries")
        for (i in 0 until setup.length()) statements += setup.getString(i)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(5) {
                    override fun onCreate(db: SupportSQLiteDatabase) = statements.forEach(db::execSQL)
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
        helper.writableDatabase
        return helper
    }

    private fun open() = Room.databaseBuilder(context, AppDatabase::class.java, name)
        .addMigrations(*AppMigrations.ALL)
        .allowMainThreadQueries()
        .build()

    @Test
    fun `old neighborhoods stay as delivery and nothing is lost`() = runBlocking {
        val v5 = createVersion5()
        v5.writableDatabase.execSQL(
            "INSERT INTO neighborhoods (id, name, deliveryFeeCents, sortOrder, active) VALUES " +
                "('b-centro', 'Centro', 700, 1, 1), ('b-ret', 'Retirar na loja', 0, 2, 1), ('b-off', 'Longe', 900, 3, 0)",
        )
        v5.close()

        val db = open()
        try {
            assertEquals(6, db.openHelper.writableDatabase.version)
            assertEquals(
                listOf(
                    Neighborhood("b-centro", "Centro", 700L, 1),
                    Neighborhood("b-ret", "Retirar na loja", 0L, 2),
                    Neighborhood("b-off", "Longe", 900L, 3, active = false),
                ),
                RoomStoreRepository(db).neighborhoods(),
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun `running the migration twice keeps the switch the owner turned on`() {
        val v5 = createVersion5()
        val sqlite = v5.writableDatabase
        sqlite.execSQL("INSERT INTO neighborhoods (id, name, deliveryFeeCents, sortOrder, active) VALUES ('b-ret', 'Retirar', 0, 1, 1)")
        AppMigrations.MIGRATION_5_6.migrate(sqlite)
        sqlite.execSQL("UPDATE neighborhoods SET isPickup = 1")
        AppMigrations.MIGRATION_5_6.migrate(sqlite)
        sqlite.query("SELECT isPickup FROM neighborhoods").use {
            assertTrue(it.moveToFirst())
            assertEquals(1, it.getInt(0))
        }
        v5.close()
    }

    @Test
    fun `backup keeps the switch and a backup from before it restores as delivery`() = runBlocking {
        val db = open()
        try {
            val repo = RoomStoreRepository(db)
            repo.saveNeighborhood(Neighborhood("b-ret", "Retirar na loja", 0L, isPickup = true))
            val transfer = LocalDataTransfer(db)
            val json = transfer.exportJson()
            transfer.erase()
            transfer.restoreJson(json)
            assertTrue(repo.neighborhoods().single().isPickup)

            val old = json.replace(Regex(",\\s*\"isPickup\"\\s*:\\s*(1|true)"), "")
            assertFalse("a cópia antiga não tem o campo", "isPickup" in old)
            transfer.erase()
            transfer.restoreJson(old)
            assertFalse(repo.neighborhoods().single().isPickup)
        } finally {
            db.close()
        }
    }
}
