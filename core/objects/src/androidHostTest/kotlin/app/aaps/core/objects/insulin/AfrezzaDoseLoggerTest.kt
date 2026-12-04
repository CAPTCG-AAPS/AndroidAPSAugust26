package app.aaps.core.objects.insulin

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.ICfg
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.insulin.InsulinManager
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.HardLimits
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AfrezzaDoseLoggerTest {

    private val config = mock<Config>()
    private val insulinManager = mock<InsulinManager>()
    private val hardLimits = mock<HardLimits>()
    private val persistence = mock<PersistenceLayer>()
    private val logger = AfrezzaDoseLogger(config, insulinManager, hardLimits, persistence, mock<DateUtil>())

    @Test
    fun recordsTheApprovedCartridgeMappingWithInhaledIdentity() = runTest {
        val inhaled = ICfg("Afrezza", 16_200_000L, 3_300_000L, isInhaled = true)
        whenever(insulinManager.insulins).thenReturn(arrayListOf(inhaled.copy(insulinLabel = "Injected", isInhaled = false), inhaled))
        whenever(hardLimits.diaInhaledRange()).thenReturn(3.0..5.0)
        whenever(hardLimits.peakInhaledRange()).thenReturn(30..75)
        val saved = mutableListOf<BS>()
        whenever(persistence.insertOrUpdateBolus(any(), any(), any(), anyOrNull())).thenAnswer {
            val bolus = it.getArgument<BS>(0)
            saved += bolus
            PersistenceLayer.TransactionResult<BS>().apply { inserted.add(bolus) }
        }

        for (units in listOf(4, 8, 12)) assertTrue(logger.record(units))

        assertEquals(listOf(2.0, 4.0, 6.0), saved.map { it.amount })
        assertTrue(saved.all { it.iCfg.isInhaled && it.ids.pumpId == null })
    }

    @Test
    fun invalidCartridgesAndClientRequestsDoNotWriteTreatments() = runTest {
        assertFalse(logger.record(6))

        whenever(config.AAPSCLIENT).thenReturn(true)
        assertFalse(logger.record(4))

        verifyNoInteractions(persistence)
    }
}
