package app.aaps.database

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import app.aaps.database.di.databaseMigrations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HistoricalRoomCompatibilityTest {

    @Test
    fun dev41V36UpgradesWithoutMarkingLegacyBolusesInhaled() = runTest {
        val directory = createTempDirectory("aaps-dev41-room-test")
        val path = "$directory/aaps.db"

        try {
            createHistoricalDatabase(path, "dev41-v36.json")

            val database = openDatabase(path)

            try {
                val bolus = database.bolusDao.getAllBoluses().single()
                assertEquals(false, bolus.insulinConfiguration.isInhaled)

                assertEquals(
                    "synthetic-room-test",
                    bolus.interfaceIDs.nightscoutId
                )

                assertEquals(
                    "Synthetic Room test",
                    bolus.insulinConfiguration.insulinLabel
                )
            } finally {
                database.close()
            }

            verifyStoredRecord(path, inhaled = false)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun august26V36UpgradesAndPreservesExistingInhaledIdentity() = runTest {
        val directory = createTempDirectory("aaps-august26-room-test")
        val path = "$directory/aaps.db"

        try {
            createHistoricalDatabase(path, "august26-v36.json")

            val database = openDatabase(path)

            try {
                val bolus = database.bolusDao.getAllBoluses().single()
                assertTrue(bolus.insulinConfiguration.isInhaled)
            } finally {
                database.close()
            }

            verifyStoredRecord(path, inhaled = true)

            BundledSQLiteDriver().open(path).use { connection ->
                connection.prepare(
                    "SELECT isInhaled FROM boluses"
                ).use {
                    assertTrue(it.step())
                    assertEquals(1L, it.getLong(0))
                }
            }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    private fun openDatabase(path: String): AppDatabase =
        Room.databaseBuilder<AppDatabase>(name = path)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .addMigrations(*databaseMigrations)
            .build()

    private fun createHistoricalDatabase(
        path: String,
        fixture: String
    ) {
        val schema = File(
            "src/jvmTest/resources/afrezza-schema/$fixture"
        )

        assertTrue(schema.exists())

        val database = Json.parseToJsonElement(
            schema.readText()
        ).jsonObject.getValue("database").jsonObject

        assertEquals(
            "36",
            database.getValue("version").jsonPrimitive.content
        )

        BundledSQLiteDriver().open(path).use { connection ->
            database.getValue("entities").jsonArray.forEach { entity ->
                val definition = entity.jsonObject
                val table = definition.getValue(
                    "tableName"
                ).jsonPrimitive.content

                fun sql(statement: String) =
                    statement.replace("\${TABLE_NAME}", table)

                connection.execSQL(
                    sql(definition.getValue("createSql").jsonPrimitive.content)
                )

                definition["indices"]?.jsonArray?.forEach { index ->
                    connection.execSQL(
                        sql(index.jsonObject.getValue("createSql").jsonPrimitive.content)
                    )
                }
            }

            database.getValue("setupQueries").jsonArray.forEach {
                connection.execSQL(it.jsonPrimitive.content)
            }

            val hasInhaledColumn = fixture == "august26-v36.json"

            val extraColumn = if (hasInhaledColumn) ", isInhaled" else ""
            val extraValue = if (hasInhaledColumn) ", 1" else ""

            connection.execSQL(
                "INSERT INTO boluses " +
                    "(version, dateCreated, isValid, timestamp, " +
                    "utcOffset, amount, type, isBasalInsulin, " +
                    "nightscoutId, insulinLabel, insulinEndTime, " +
                    "insulinPeakTime, concentration$extraColumn) " +
                    "VALUES (1, 0, 1, 1000, 0, 1.25, 'NORMAL', 0, " +
                    "'synthetic-room-test', 'Synthetic Room test', " +
                    "18000000, 4500000, 1.0$extraValue)"
            )

            connection.execSQL(
                "INSERT INTO profileSwitches " +
                    "(version, dateCreated, isValid, timestamp, " +
                    "utcOffset, basalBlocks, isfBlocks, icBlocks, " +
                    "targetBlocks, glucoseUnit, profileName, " +
                    "timeshift, percentage, duration, nightscoutId, " +
                    "insulinLabel, insulinEndTime, insulinPeakTime, " +
                    "concentration$extraColumn) " +
                    "VALUES (1, 0, 1, 2000, 0, '[]', '[]', '[]', " +
                    "'[]', 'MGDL', 'Synthetic profile', 0, 100, 0, " +
                    "'synthetic-ps', 'Synthetic insulin', " +
                    "18000000, 4500000, 1.0$extraValue)"
            )

            connection.execSQL(
                "INSERT INTO effectiveProfileSwitches " +
                    "(version, dateCreated, isValid, timestamp, " +
                    "utcOffset, basalBlocks, isfBlocks, icBlocks, " +
                    "targetBlocks, glucoseUnit, originalProfileName, " +
                    "originalCustomizedName, originalTimeshift, " +
                    "originalPercentage, originalDuration, originalEnd, " +
                    "nightscoutId, insulinLabel, insulinEndTime, " +
                    "insulinPeakTime, concentration$extraColumn) " +
                    "VALUES (1, 0, 1, 3000, 0, '[]', '[]', '[]', " +
                    "'[]', 'MGDL', 'Synthetic profile', " +
                    "'Synthetic profile', 0, 100, 0, 0, " +
                    "'synthetic-eps', 'Synthetic insulin', " +
                    "18000000, 4500000, 1.0$extraValue)"
            )

            connection.execSQL("PRAGMA user_version = 36")
        }
    }

    private fun verifyStoredRecord(path: String, inhaled: Boolean) {
        BundledSQLiteDriver().open(path).use { connection ->
            connection.prepare(
                "SELECT nightscoutId, insulinLabel, insulinEndTime, " +
                    "insulinPeakTime, concentration, amount FROM boluses"
            ).use {
                assertTrue(it.step())
                assertEquals("synthetic-room-test", it.getText(0))
                assertEquals("Synthetic Room test", it.getText(1))
                assertEquals(18000000L, it.getLong(2))
                assertEquals(4500000L, it.getLong(3))
                assertEquals(1.0, it.getDouble(4))
                assertEquals(1.25, it.getDouble(5))
                assertTrue(!it.step())
            }

            for ((table, id) in listOf("profileSwitches" to "synthetic-ps", "effectiveProfileSwitches" to "synthetic-eps")) {
                connection.prepare(
                    "SELECT nightscoutId, insulinLabel, insulinEndTime, insulinPeakTime, concentration, isInhaled FROM $table"
                ).use {
                    assertTrue(it.step())
                    assertEquals(id, it.getText(0))
                    assertEquals("Synthetic insulin", it.getText(1))
                    assertEquals(18000000L, it.getLong(2))
                    assertEquals(4500000L, it.getLong(3))
                    assertEquals(1.0, it.getDouble(4))
                    assertEquals(if (inhaled) 1L else 0L, it.getLong(5))
                    assertTrue(!it.step())
                }
            }
            connection.prepare("PRAGMA user_version").use {
                assertTrue(it.step())
                assertEquals(37L, it.getLong(0))
            }

            connection.prepare("PRAGMA integrity_check").use {
                assertTrue(it.step())
                assertEquals("ok", it.getText(0))
            }
        }
    }
}
