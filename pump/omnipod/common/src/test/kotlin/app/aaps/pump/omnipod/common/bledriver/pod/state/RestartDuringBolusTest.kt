package app.aaps.pump.omnipod.common.bledriver.pod.state

import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.omnipod.common.bledriver.pod.definition.ActivationProgress
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlertType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.BolusType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.DeliveryStatus
import app.aaps.pump.omnipod.common.bledriver.pod.definition.PodStatus
import app.aaps.pump.omnipod.common.keys.DashStringNonPreferenceKey
import app.aaps.shared.tests.TestBase
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever
import java.util.EnumSet

/**
 * The app is killed while the pod gives a bolus, and starts again. The bolus pulses must still count as bolus, also
 * the ones the pod gave while the app was not running.
 *
 * Seen on a real Dash pod (2026-12-21): the first status read after the restart counted 16 bolus pulses as basal. The
 * record of the bolus was made at its confirmation, but it was not stored. After the restart the stored record was
 * the one of the bolus before, which was complete.
 *
 * The preferences are one text in memory, so a new manager reads what the old one stored, as after a kill.
 */
class RestartDuringBolusTest : TestBase() {

    @Mock lateinit var preferences: Preferences

    private var stored: String? = null

    @BeforeEach
    fun setUp() {
        stored = null
        whenever(preferences.put(eq(DashStringNonPreferenceKey.PodState), any())).thenAnswer {
            stored = it.getArgument(1)
            Unit
        }
        whenever(preferences.getIfExists(DashStringNonPreferenceKey.PodState)).thenAnswer { stored }
        whenever(preferences.get(DashStringNonPreferenceKey.PodState)).thenAnswer { stored.orEmpty() }
    }

    private fun newManager() = OmnipodDashPodStateManagerImpl(aapsLogger, rxBus, preferences)

    /** A status answer, stored as `updateFromDefaultStatusResponse` stores it. */
    private fun OmnipodDashPodStateManagerImpl.answer(totalPulses: Int, bolusPulsesRemaining: Int) {
        updatePodState(
            deliveryStatus = DeliveryStatus.BOLUS_AND_BASAL_ACTIVE,
            podStatus = PodStatus.RUNNING_ABOVE_MIN_VOLUME,
            totalPulsesDelivered = totalPulses.toShort(),
            reservoirPulsesRemaining = 1000,
            sequenceNumberOfLastProgrammingCommand = 0,
            minutesSinceActivation = 60,
            activeAlerts = EnumSet.noneOf(AlertType::class.java),
            bolusPulsesRemaining = bolusPulsesRemaining.toShort()
        )
        commitEapAkaSequenceNumber()
    }

    /**
     * The pod before the bolus: 60 pulses, 59 of them bolus pulses. The last bolus is complete: as on the real pod,
     * a basal correction.
     */
    private fun OmnipodDashPodStateManagerImpl.startTheBolus() {
        activationProgress = ActivationProgress.COMPLETED
        podState.pulsesDelivered = 60
        podState.bolusPulsesDelivered = 59
        createLastBolus(requestedUnits = 0.05, historyId = 1L, bolusType = BolusType.BASAL_CORRECTION)
        markLastBolusComplete()
        commitEapAkaSequenceNumber()

        answer(totalPulses = 60, bolusPulsesRemaining = BOLUS_PULSES)
        createLastBolus(requestedUnits = BOLUS_UNITS, historyId = BOLUS_HISTORY_ID, bolusType = BolusType.DEFAULT)
    }

    @Test
    fun `without a restart the bolus pulses count as bolus`() {
        val sut = newManager()
        sut.startTheBolus()

        sut.answer(totalPulses = 76, bolusPulsesRemaining = 4)
        assertWithMessage("bolus pulses after 16 of 20").that(sut.podState.bolusPulsesDelivered).isEqualTo(59 + 16)

        sut.answer(totalPulses = 80, bolusPulsesRemaining = 0)
        assertWithMessage("bolus pulses at the end").that(sut.podState.bolusPulsesDelivered).isEqualTo(59 + 20)
    }

    @Test
    fun `after a restart during the bolus the bolus pulses count as bolus`() {
        newManager().startTheBolus()

        // The app is killed and starts again: a new manager with the stored state.
        val sut = newManager()
        sut.onStart()
        sut.answer(totalPulses = 76, bolusPulsesRemaining = 4)
        assertWithMessage("bolus pulses after 16 of 20, read after the restart")
            .that(sut.podState.bolusPulsesDelivered).isEqualTo(59 + 16)

        sut.answer(totalPulses = 80, bolusPulsesRemaining = 0)
        assertWithMessage("bolus pulses at the end").that(sut.podState.bolusPulsesDelivered).isEqualTo(59 + 20)
    }

    @Test
    fun `after completion is saved a restart keeps the stopped bolus complete`() {
        val sut = newManager()
        sut.startTheBolus()
        sut.answer(totalPulses = 76, bolusPulsesRemaining = 4)

        sut.markLastBolusComplete()

        val restarted = newManager()
        restarted.onStart()
        val bolus = checkNotNull(restarted.lastBolus)
        assertWithMessage("completion is persisted before another status arrives").that(bolus.deliveryComplete).isTrue()
        assertWithMessage("remaining insulin is preserved").that(bolus.bolusUnitsRemaining).isWithin(0.001).of(0.2)
        restarted.answer(totalPulses = 77, bolusPulsesRemaining = 4)
        assertWithMessage("subsequent basal pulses do not count as bolus").that(restarted.podState.bolusPulsesDelivered).isEqualTo(75)
    }

    @Test
    fun `a correction pulse after a restart counts as basal`() {
        newManager().apply {
            activationProgress = ActivationProgress.COMPLETED
            podState.pulsesDelivered = 60
            podState.bolusPulsesDelivered = 59
            answer(totalPulses = 60, bolusPulsesRemaining = 1)
            createLastBolus(requestedUnits = 0.05, historyId = 1L, bolusType = BolusType.BASAL_CORRECTION)
        }

        val restarted = newManager()
        restarted.onStart()
        assertWithMessage("restored bolus type").that(restarted.lastBolus?.bolusType).isEqualTo(BolusType.BASAL_CORRECTION)
        restarted.answer(totalPulses = 61, bolusPulsesRemaining = 0)

        assertWithMessage("correction pulse stays out of the bolus total").that(restarted.podState.bolusPulsesDelivered).isEqualTo(59)
        assertWithMessage("the total includes the correction pulse").that(restarted.podState.pulsesDelivered).isEqualTo(61)
    }

    private companion object {

        const val BOLUS_UNITS = 1.0
        const val BOLUS_PULSES = 20
        const val BOLUS_HISTORY_ID = 2L
    }
}
