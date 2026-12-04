package app.aaps.database.persistence.converters

import app.aaps.core.data.model.ICfg
import app.aaps.database.entities.embedments.InsulinConfiguration
import kotlin.test.Test
import kotlin.test.assertEquals

class InsulinConfigurationExtensionTest {

    @Test
    fun fromDbPreservesAllFields() {
        val stored = InsulinConfiguration(
            insulinLabel = "Test insulin",
            insulinEndTime = 28_800_000L,
            insulinPeakTime = 4_500_000L,
            concentration = 1.0
        )

        val result = stored.fromDb()

        assertEquals(stored.insulinLabel, result.insulinLabel)
        assertEquals(stored.insulinEndTime, result.insulinEndTime)
        assertEquals(stored.insulinPeakTime, result.insulinPeakTime)
        assertEquals(stored.concentration, result.concentration)
    }

    @Test
    fun toDbPreservesAllFields() {
        val config = ICfg(
            insulinLabel = "Test insulin",
            insulinEndTime = 28_800_000L,
            insulinPeakTime = 4_500_000L,
            concentration = 2.0
        )

        val result = config.toDb()

        assertEquals(config.insulinLabel, result.insulinLabel)
        assertEquals(config.insulinEndTime, result.insulinEndTime)
        assertEquals(config.insulinPeakTime, result.insulinPeakTime)
        assertEquals(config.concentration, result.concentration)
    }

    @Test
    fun roundTripPreservesConfiguration() {
        val original = ICfg(
            insulinLabel = "Round trip test",
            insulinEndTime = 28_800_000L,
            insulinPeakTime = 4_500_000L,
            concentration = 2.0,
            isInhaled = true
        )

        val restored = original.toDb().fromDb()

        assertEquals(original.insulinLabel, restored.insulinLabel)
        assertEquals(original.insulinEndTime, restored.insulinEndTime)
        assertEquals(original.insulinPeakTime, restored.insulinPeakTime)
        assertEquals(original.concentration, restored.concentration)
        assertEquals(original.isInhaled, restored.isInhaled)
    }

    @Test
    fun roundTripPreservesMigrationSentinel() {
        val original = InsulinConfiguration(
            insulinLabel = "",
            insulinEndTime = -1L,
            insulinPeakTime = -1L,
            concentration = 1.0
        )

        val restored = original.fromDb().toDb()

        assertEquals(original.insulinLabel, restored.insulinLabel)
        assertEquals(-1L, restored.insulinEndTime)
        assertEquals(-1L, restored.insulinPeakTime)
        assertEquals(original.concentration, restored.concentration)
        assertEquals(original.isInhaled, restored.isInhaled)
    }
}
