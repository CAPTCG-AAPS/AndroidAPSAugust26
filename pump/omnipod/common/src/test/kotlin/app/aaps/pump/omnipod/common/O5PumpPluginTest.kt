package app.aaps.pump.omnipod.common

import app.aaps.core.interfaces.configuration.ExternalOptions

import app.aaps.core.data.pump.defs.ManufacturerType
import app.aaps.core.data.model.BS
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.protection.ProtectionCheck
import app.aaps.core.interfaces.pump.BlePreCheck
import app.aaps.core.interfaces.pump.BolusProgressData
import app.aaps.core.interfaces.pump.DetailedBolusInfo
import app.aaps.core.interfaces.pump.PumpProfile
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5RegistrationData
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.queue.CustomCommand
import app.aaps.pump.omnipod.common.bledriver.comm.O5BleManager
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.MessageIOException
import app.aaps.pump.omnipod.common.bledriver.pod.command.DeactivateCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.GetStatusCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.ProgramAlertsCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.ProgramBasalCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.ProgramBeepsCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.ProgramBolusCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.ProgramTempBasalCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.StopDeliveryCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.SuspendDeliveryCommand
import app.aaps.pump.omnipod.common.bledriver.pod.response.DefaultStatusResponse
import app.aaps.pump.omnipod.common.bledriver.pod.command.base.Command
import app.aaps.pump.omnipod.common.bledriver.event.PodEvent
import app.aaps.pump.omnipod.common.bledriver.pod.definition.ActivationProgress
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlarmType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlertType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.BasalProgram
import app.aaps.pump.omnipod.common.bledriver.pod.definition.DeliveryStatus
import app.aaps.pump.omnipod.common.bledriver.pod.definition.O5_FIXED_NONCE
import app.aaps.pump.omnipod.common.bledriver.pod.definition.PodStatus
import app.aaps.pump.omnipod.common.bledriver.pod.definition.ProgramReminder
import app.aaps.pump.omnipod.common.bledriver.pod.state.InMemoryO5PodStateManager
import app.aaps.pump.omnipod.common.bledriver.pod.security.O5RegistrationCipher
import app.aaps.pump.omnipod.common.bledriver.pod.state.O5PodStateManager
import app.aaps.pump.omnipod.common.bledriver.pod.state.PersistedO5PodStateManager
import app.aaps.pump.omnipod.common.bledriver.pod.state.basalPulsesDelivered
import app.aaps.pump.omnipod.common.keys.O5StringNonPreferenceKey
import app.aaps.pump.omnipod.common.keys.OmnipodBooleanPreferenceKey
import app.aaps.pump.omnipod.common.queue.command.CommandDeactivatePod
import app.aaps.pump.omnipod.common.queue.command.CommandDeliverBasalCorrection
import app.aaps.pump.omnipod.common.queue.command.CommandDisableSuspendAlerts
import app.aaps.pump.omnipod.common.queue.command.CommandHandleTimeChange
import app.aaps.pump.omnipod.common.queue.command.CommandPairNewPod
import app.aaps.pump.omnipod.common.queue.command.CommandPlayTestBeep
import app.aaps.pump.omnipod.common.queue.command.CommandResumeDelivery
import app.aaps.pump.omnipod.common.queue.command.CommandSilenceAlerts
import app.aaps.pump.omnipod.common.queue.command.CommandSuspendDelivery
import app.aaps.pump.omnipod.common.queue.command.CommandUpdateAlertConfiguration
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import io.reactivex.rxjava3.core.Observable
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import java.util.TimeZone

/**
 * Covers the safety-relevant gating logic and simple property surface of [O5PumpPlugin] -
 * not exhaustive RxJava-flow coverage (no other pump plugin in this codebase unit-tests its
 * full blocking-RxJava dosing flow either, see [app.aaps.pump.omnipod.eros
 * .OmnipodErosPumpPluginTest] for the closest precedent). Focus: the gates that must reject
 * *before* any BLE command is sent (reservoir check, bolus-already-in-progress check,
 * no-op temp-basal-cancel), the `isBusy()`/`isConnected()`/`isInitialized()` state
 * transitions (the exact thing that caused the queue-deadlock bug during development), and
 * `executeCustomCommand` routing.
 */
class O5PumpPluginTest : TestBaseWithProfile() {

    @Mock lateinit var bleManager: O5BleManager
    @Mock lateinit var podStateManager: O5PodStateManager
    @Mock lateinit var pumpSync: PumpSync
    @Mock lateinit var commandQueue: CommandQueue
    @Mock lateinit var bolusProgressData: BolusProgressData
    @Mock lateinit var protectionCheck: ProtectionCheck
    @Mock lateinit var blePreCheck: BlePreCheck

    private lateinit var plugin: O5PumpPlugin

    @BeforeEach
    fun setup() {
        // No programming sequence is known until a test supplies one from the pod.
        whenever(podStateManager.sequenceNumberOfLastProgrammingCommand).thenReturn(null)
        plugin = createPlugin(podStateManager)
        // TestBaseWithProfile's rh mock only stubs a handful of generic strings (ok/error/
        // mgdl/mmol) - these are the ones O5PumpPlugin itself uses for PumpEnactResult
        // comments/warnings, needed so String.format(rh.gs(id), ...) doesn't NPE on a null
        // template in the gs(Int, String) etc. overload stubs.
        whenever(rh.gs(R.string.omnipod_5_error_not_enough_insulin)).thenReturn("Not enough insulin")
        whenever(rh.gs(R.string.omnipod_5_error_bolus_already_in_progress)).thenReturn("Bolus already in progress")
        whenever(rh.gs(R.string.omnipod_5_error_extended_bolus_not_supported)).thenReturn("Extended bolus not supported")
        whenever(rh.gs(R.string.omnipod_common_error_unsupported_custom_command)).thenReturn("Unsupported custom command: %1\$s")
        whenever(rh.gs(R.string.omnipod_5_error_no_active_profile)).thenReturn("No active profile")
        whenever(rh.gs(R.string.omnipod_5_error_no_active_alerts)).thenReturn("No active alerts")
        whenever(rh.gs(R.string.omnipod_5_error_unresolved_dose_pending)).thenReturn("Earlier dose unconfirmed")
        whenever(rh.gs(R.string.omnipod_common_pod_status_no_active_pod)).thenReturn("No Active Pod")
        whenever(rh.gs(R.string.omnipod_common_alert_delivery_suspended)).thenReturn("Insulin delivery is suspended")
        whenever(rh.gs(R.string.omnipod_common_error_time_out_of_sync)).thenReturn("Pod time out of sync")
    }

    // -- isBusy / isConnected / isInitialized (the exact bug class already hit once) -------

    @Test
    fun `isBusy is false when activation has not started - pairing must never be blocked`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.NOT_STARTED)

        assertThat(plugin.isBusy()).isFalse()
    }

    @Test
    fun `isBusy is true while activation is in progress`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.GOT_POD_VERSION)

        assertThat(plugin.isBusy()).isTrue()
    }

    @Test
    fun `isBusy is false once activation is completed`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.COMPLETED)

        assertThat(plugin.isBusy()).isFalse()
    }

    @Test
    fun `isInitialized is true only when activation is fully completed`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.COMPLETED)
        assertThat(plugin.isInitialized()).isTrue()

        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.PRIME_COMPLETED)
        assertThat(plugin.isInitialized()).isFalse()
    }

    @Test
    fun `isConnected is true when unpaired - nothing to connect to yet`() {
        whenever(podStateManager.ltk).thenReturn(null)

        assertThat(plugin.isConnected()).isTrue()
    }

    @Test
    fun `isConnected reflects bluetoothConnectionState once paired`() {
        whenever(podStateManager.ltk).thenReturn(byteArrayOf(1))
        whenever(podStateManager.bluetoothConnectionState).thenReturn(O5PodStateManager.BluetoothConnectionState.CONNECTED)
        assertThat(plugin.isConnected()).isTrue()

        whenever(podStateManager.bluetoothConnectionState).thenReturn(O5PodStateManager.BluetoothConnectionState.DISCONNECTED)
        assertThat(plugin.isConnected()).isFalse()
    }

    // -- deliverTreatment: guards that must reject before any BLE command is sent ----------

    @Test
    fun `deliverTreatment rejects carbs`() {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { plugin.deliverTreatment(DetailedBolusInfo().also { it.carbs = 5.0; it.insulin = 1.0 }) }
        }
    }

    @Test
    fun `deliverTreatment rejects non-positive insulin`() {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { plugin.deliverTreatment(DetailedBolusInfo().also { it.carbs = 0.0; it.insulin = 0.0 }) }
        }
    }

    @Test
    fun `deliverTreatment rejects a bolus larger than the reservoir without sending any command`() {
        whenever(podStateManager.reservoirPulsesRemaining).thenReturn(20) // 20 * 0.05 = 1.0 U
        whenever(podStateManager.lastStatusResponseReceived).thenReturn(System.currentTimeMillis())
        whenever(podStateManager.lastBolusStartTime).thenReturn(null)
        whenever(podStateManager.lastBolusRequestedUnits).thenReturn(null)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)

        val result = runBlocking {
            plugin.deliverTreatment(DetailedBolusInfo().also { it.carbs = 0.0; it.insulin = 5.0 })
        }

        assertThat(result.success).isFalse()
        assertThat(result.enacted).isFalse()
        assertThat(result.bolusDelivered).isEqualTo(0.0)
        verify(bleManager, never()).sendCommand(any(), any())
    }

    @Test
    fun `deliverTreatment rejects when a bolus is already delivering without sending any command`() {
        whenever(podStateManager.reservoirPulsesRemaining).thenReturn(2000) // plenty
        whenever(podStateManager.lastStatusResponseReceived).thenReturn(System.currentTimeMillis())
        whenever(podStateManager.lastBolusStartTime).thenReturn(null)
        whenever(podStateManager.lastBolusRequestedUnits).thenReturn(null)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BOLUS_AND_BASAL_ACTIVE)

        val result = runBlocking {
            plugin.deliverTreatment(DetailedBolusInfo().also { it.carbs = 0.0; it.insulin = 1.0 })
        }

        assertThat(result.success).isFalse()
        assertThat(result.enacted).isFalse()
        verify(bleManager, never()).sendCommand(any(), any())
    }

    // -- temp basal --------------------------------------------------------------------------

    @Test
    fun `setTempBasalPercent is unsupported`() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking { plugin.setTempBasalPercent(80, 30, false, PumpSync.TemporaryBasalType.NORMAL) }
        }
    }

    @Test
    fun `cancelTempBasal is a no-op when nothing is running - never touches the pod`() {
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)

        val result = runBlocking {
            whenever(pumpSync.expectedPumpState()).thenReturn(
                PumpSync.PumpState(temporaryBasal = null, extendedBolus = null, bolus = null, profile = null, serialNumber = "")
            )
            plugin.cancelTempBasal(false)
        }

        assertThat(result.success).isTrue()
        assertThat(result.enacted).isFalse()
        verify(bleManager, never()).sendCommand(any(), any())
    }

    // -- executeCustomCommand routing ---------------------------------------------------------

    @Test
    fun `executeCustomCommand pairs a new pod for CommandPairNewPod`() {
        whenever(bleManager.pairNewPod()).thenReturn(Observable.empty<PodEvent>())

        val result = plugin.executeCustomCommand(CommandPairNewPod())

        assertThat(result).isNotNull()
        assertThat(result!!.success).isTrue()
        assertThat(result.enacted).isTrue()
        verify(bleManager).pairNewPod()
    }

    @Test
    fun `executeCustomCommand rejects an unrecognized custom command`() {
        val unknown = object : CustomCommand {
            override val statusDescription = "UNKNOWN"
        }

        val result = plugin.executeCustomCommand(unknown)

        assertThat(result).isNotNull()
        assertThat(result!!.success).isFalse()
        assertThat(result.enacted).isFalse()
    }

    @Test
    fun `confirmed deactivation removes the bond before clearing the pod and its display`() {
        seedPodDisplay()
        whenever(bleManager.sendCommand(argThat<Command> { this is DeactivateCommand }, eq(DefaultStatusResponse::class)))
            .thenAnswer { Observable.just<PodEvent>(PodEvent.ResponseReceived(it.getArgument<Command>(0), mock<DefaultStatusResponse>())) }

        val result = plugin.executeCustomCommand(CommandDeactivatePod())

        assertThat(result.success).isTrue()
        assertThat(result.enacted).isTrue()
        assertPodRemoved()
    }

    @Test
    fun `discard removes the bond before clearing the pod and its display`() {
        seedPodDisplay()

        plugin.discardPod()

        verify(bleManager, never()).sendCommand(argThat<Command> { this is DeactivateCommand }, any())
        assertPodRemoved()
    }

    private fun seedPodDisplay() {
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(podStateManager.reservoirPulsesRemaining).thenReturn(400)
        whenever(podStateManager.lastStatusResponseReceived).thenReturn(12_345L)
        whenever(podStateManager.lastUserBolusStartTime).thenReturn(10_000L)
        whenever(podStateManager.lastUserBolusRequestedUnits).thenReturn(1.0)
        whenever(bleManager.sendCommand(argThat<Command> { this is ProgramBeepsCommand }, eq(DefaultStatusResponse::class)))
            .thenAnswer { Observable.just<PodEvent>(PodEvent.ResponseReceived(it.getArgument<Command>(0), mock<DefaultStatusResponse>())) }
        assertThat(plugin.executeCustomCommand(CommandPlayTestBeep()).success).isTrue()
        assertOldPodDisplay()
    }

    private fun assertOldPodDisplay() {
        assertThat(plugin.reservoirLevel.value.cU).isEqualTo(20.0)
        assertThat(plugin.lastDataTime.value).isEqualTo(12_345L)
        assertThat(plugin.lastBolusTime.value).isEqualTo(10_000L)
        assertThat(plugin.lastBolusAmount.value?.cU).isEqualTo(1.0)
    }

    private fun assertPodRemoved() {
        inOrder(bleManager, podStateManager) {
            verify(bleManager).removeBond()
            verify(podStateManager).reset()
        }
        assertThat(plugin.reservoirLevel.value.cU).isEqualTo(0.0)
        assertThat(plugin.lastDataTime.value).isEqualTo(0L)
        assertThat(plugin.lastBolusTime.value).isNull()
        assertThat(plugin.lastBolusAmount.value).isNull()
    }

    @Test
    fun `an alarm reply confirming deactivation completes faulted pod deactivation`() {
        var podStatus = PodStatus.ALARM
        seedPodDisplay()
        whenever(podStateManager.podStatus).thenAnswer { podStatus }
        whenever(bleManager.sendCommand(argThat<Command> { this is DeactivateCommand }, eq(DefaultStatusResponse::class)))
            .thenReturn(Observable.defer<PodEvent> {
                // The BLE manager applies the alarm reply before surfacing the read error.
                podStatus = PodStatus.DEACTIVATED
                Observable.error(MessageIOException("Pod replied with alarm status"))
            })

        val result = plugin.executeCustomCommand(CommandDeactivatePod())

        assertThat(result.success).isTrue()
        assertThat(result.enacted).isTrue()
        assertPodRemoved()
        verify(notificationManager).dismiss(NotificationId.OMNIPOD_POD_FAULT)
    }

    @ParameterizedTest
    @EnumSource(value = PodStatus::class, names = ["ALARM", "DEACTIVATED"])
    fun `a lost deactivation reply leaves the pod registered`(cachedStatus: PodStatus) {
        seedPodDisplay()
        whenever(podStateManager.podStatus).thenReturn(cachedStatus)
        whenever(bleManager.sendCommand(argThat<Command> { this is DeactivateCommand }, eq(DefaultStatusResponse::class)))
            .thenReturn(Observable.error(MessageIOException("Lost deactivation reply")))

        val result = plugin.executeCustomCommand(CommandDeactivatePod())

        assertThat(result.success).isFalse()
        assertThat(result.enacted).isFalse()
        verify(bleManager, never()).removeBond()
        verify(podStateManager, never()).reset()
        verify(notificationManager, never()).dismiss(NotificationId.OMNIPOD_POD_FAULT)
        assertOldPodDisplay()
    }

    @Test
    fun `executeCustomCommand silences alerts for CommandSilenceAlerts when there are active alerts`() {
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(podStateManager.activeAlerts).thenReturn(java.util.EnumSet.of(AlertType.LOW_RESERVOIR))
        whenever(bleManager.sendCommand(any(), any())).thenReturn(Observable.empty())

        val result = plugin.executeCustomCommand(CommandSilenceAlerts())

        assertThat(result!!.success).isTrue()
        assertThat(result.enacted).isTrue()
        verify(bleManager).sendCommand(any(), any())
    }

    @Test
    fun `executeCustomCommand rejects CommandSilenceAlerts when there are no active alerts`() {
        whenever(podStateManager.activeAlerts).thenReturn(null)

        val result = plugin.executeCustomCommand(CommandSilenceAlerts())

        assertThat(result!!.success).isFalse()
        assertThat(result.enacted).isFalse()
        verify(bleManager, never()).sendCommand(any(), any())
    }

    @Test
    fun `executeCustomCommand suspends delivery for CommandSuspendDelivery`() {
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.SUSPENDED)
        whenever(bleManager.sendCommand(any(), any())).thenAnswer {
            Observable.just<PodEvent>(PodEvent.ResponseReceived(it.getArgument<Command>(0), mock<DefaultStatusResponse>()))
        }
        // Suspending now also records a zero temporary basal, which reads the expected state.
        runBlocking {
            whenever(pumpSync.expectedPumpState()).thenReturn(
                PumpSync.PumpState(temporaryBasal = null, extendedBolus = null, bolus = null, profile = null, serialNumber = "")
            )
        }

        val result = plugin.executeCustomCommand(CommandSuspendDelivery())

        assertThat(result!!.success).isTrue()
        assertThat(result.enacted).isTrue()
        verify(bleManager).sendCommand(any(), any())
        verify(podStateManager).deliverySuspended = true
    }

    @ParameterizedTest
    @EnumSource(value = DeliveryStatus::class, names = ["SUSPENDED", "BASAL_ACTIVE"])
    fun `a later status reply settles a lost suspend reply`(reported: DeliveryStatus) = runBlocking<Unit> {
        val state = InMemoryO5PodStateManager().apply {
            podId = 12345L
            ltk = byteArrayOf(1)
            activationProgress = ActivationProgress.COMPLETED
            suspendAlertsEnabled = false
        }
        val driver = createPlugin(state)
        val status = mock<DefaultStatusResponse>()
        whenever(status.deliveryStatus).thenReturn(reported)
        whenever(bleManager.connect()).thenReturn(Observable.empty())
        whenever(bleManager.sendCommand(argThat<Command> { this is SuspendDeliveryCommand }, eq(DefaultStatusResponse::class)))
            .thenReturn(Observable.error(IllegalStateException("Lost suspend reply")))
        whenever(bleManager.sendCommand(argThat<Command> { this is GetStatusCommand }, eq(DefaultStatusResponse::class))).thenAnswer {
            val command = it.getArgument<Command>(0)
            Observable.defer {
                state.updateFromDefaultStatusResponse(status)
                Observable.just<PodEvent>(PodEvent.ResponseReceived(command, status))
            }
        }
        val suspended = reported == DeliveryStatus.SUSPENDED
        whenever(pumpSync.expectedPumpState()).thenReturn(
            noRunningTempBasal(),
            if (suspended) zeroTempBasalAlreadyRunning() else noRunningTempBasal()
        )

        val result = driver.executeCustomCommand(CommandSuspendDelivery())

        assertThat(result.success).isFalse()
        assertThat(state.deliverySuspended).isFalse()
        val pending = requireNotNull(state.pendingDoseCommand)
        assertThat(pending.type).isEqualTo(O5PodStateManager.PendingDoseType.SUSPEND)

        driver.getPumpStatus("test")

        assertThat(state.pendingDoseCommand).isNull()
        assertThat(state.deliverySuspended).isEqualTo(suspended)
        assertThat(state.suspendAlertsEnabled).isEqualTo(suspended)
        verify(pumpSync, times(if (suspended) 1 else 0)).syncTemporaryBasalWithPumpId(
            eq(pending.startedAt), any(), any(), eq(true),
            eq(PumpSync.TemporaryBasalType.PUMP_SUSPEND), eq(pending.startedAt), eq(PumpType.OMNIPOD_5), eq("12345")
        )
    }

    @Test
    fun `executeCustomCommand plays a test beep for CommandPlayTestBeep`() {
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(bleManager.sendCommand(any(), any())).thenReturn(Observable.empty())

        val result = plugin.executeCustomCommand(CommandPlayTestBeep())

        assertThat(result!!.success).isTrue()
        assertThat(result.enacted).isTrue()
        verify(bleManager).sendCommand(any(), any())
    }

    @Test
    fun `executeCustomCommand for CommandResumeDelivery fails cleanly when there is no active profile`() {
        runBlocking {
            whenever(pumpSync.expectedPumpState()).thenReturn(
                PumpSync.PumpState(temporaryBasal = null, extendedBolus = null, bolus = null, profile = null, serialNumber = "")
            )

            val result = plugin.executeCustomCommand(CommandResumeDelivery())

            assertThat(result!!.success).isFalse()
            assertThat(result.enacted).isFalse()
            verify(bleManager, never()).sendCommand(any(), any())
        }
    }

    @Test
    fun `executeCustomCommand for CommandHandleTimeChange fails cleanly when there is no active profile`() {
        runBlocking {
            whenever(pumpSync.expectedPumpState()).thenReturn(
                PumpSync.PumpState(temporaryBasal = null, extendedBolus = null, bolus = null, profile = null, serialNumber = "")
            )

            val result = plugin.executeCustomCommand(CommandHandleTimeChange(true))

            assertThat(result!!.success).isFalse()
            assertThat(result.enacted).isFalse()
            verify(bleManager, never()).sendCommand(any(), any())
        }
    }

    // -- simple property surface --------------------------------------------------------------

    @Test
    fun `manufacturer, model, and DST support are fixed`() {
        assertThat(plugin.manufacturer()).isEqualTo(ManufacturerType.Insulet)
        assertThat(plugin.model()).isEqualTo(PumpType.OMNIPOD_5)
        assertThat(plugin.canHandleDST()).isFalse()
        assertThat(plugin.isFakingTempsByExtendedBoluses).isFalse()
    }

    @Test
    fun `serialNumber falls back to a placeholder before pairing`() {
        whenever(podStateManager.podId).thenReturn(null)
        assertThat(plugin.serialNumber()).isEqualTo("O5-unpaired")

        whenever(podStateManager.podId).thenReturn(4242L)
        assertThat(plugin.serialNumber()).isEqualTo("4242")
    }

    @Test
    fun `extended bolus is unsupported`() {
        val deliver = runBlocking { plugin.setExtendedBolus(1.0, 60) }
        assertThat(deliver.success).isFalse()

        val cancel = runBlocking { plugin.cancelExtendedBolus() }
        assertThat(cancel.success).isFalse()
    }

    // -- isThisProfileSet early-outs ----------------------------------------------------------

    @Test
    fun `isThisProfileSet is true before pairing - prevents premature basal-set attempts`() {
        whenever(podStateManager.ltk).thenReturn(null)

        assertThat(plugin.isThisProfileSet(mock())).isTrue()
    }

    @ParameterizedTest
    @EnumSource(value = ActivationProgress::class, names = ["PHASE_1_COMPLETED", "CANNULA_INSERTED"])
    fun `a paired pod still activating does not request a profile write`(progress: ActivationProgress) {
        whenever(podStateManager.ltk).thenReturn(byteArrayOf(1))
        whenever(podStateManager.activationProgress).thenReturn(progress)
        whenever(podStateManager.deliverySuspended).thenReturn(true)

        assertThat(plugin.isThisProfileSet(mock())).isTrue()
    }

    private fun createPlugin(state: O5PodStateManager) = O5PumpPlugin(
        aapsLogger, rh, preferences, commandQueue, bleManager, state, pumpSync,
        notificationManager, pumpEnactResultProvider, bolusProgressData, protectionCheck, blePreCheck, config
    )

    @ParameterizedTest
    @EnumSource(value = PodStatus::class, names = ["ALARM", "DEACTIVATED"])
    fun `profile writes are skipped when the pod can no longer deliver`(status: PodStatus) = runBlocking<Unit> {
        val driver = createPlugin(suspendedPodState(status))
        val profile = mock<PumpProfile>()

        assertThat(driver.isThisProfileSet(profile)).isTrue()
        val queuedWrite = driver.setNewBasalProfile(profile)

        assertThat(queuedWrite.success).isFalse()
        assertThat(queuedWrite.enacted).isFalse()
        verify(bleManager, never()).sendCommand(any(), any())
    }

    @Test
    fun `a fully activated suspended pod can still receive a profile write`() = runBlocking<Unit> {
        val state = suspendedPodState(PodStatus.RUNNING_ABOVE_MIN_VOLUME).apply { podId = 12345L }
        val driver = createPlugin(state)
        val profile = mock<PumpProfile>()
        whenever(profile.getBasalValues()).thenReturn(arrayOf(Profile.ProfileValue(0, 1.0)))
        whenever(pumpSync.expectedPumpState()).thenReturn(noRunningTempBasal())
        whenever(bleManager.sendCommand(any(), eq(DefaultStatusResponse::class))).thenAnswer {
            Observable.just<PodEvent>(PodEvent.ResponseReceived(it.getArgument<Command>(0), mock<DefaultStatusResponse>()))
        }

        assertThat(driver.isThisProfileSet(profile)).isFalse()
        val result = driver.setNewBasalProfile(profile)

        assertThat(result.success).isTrue()
        assertThat(result.enacted).isTrue()
        verify(bleManager).sendCommand(argThat<Command> { this is ProgramBasalCommand }, eq(DefaultStatusResponse::class))
        assertThat(state.deliverySuspended).isFalse()
    }

    @ParameterizedTest
    @CsvSource("true, true", "true, false", "false, true")
    fun `a lost basal profile reply requires fresh status with the write sequence`(replies: Boolean, sequenceMatches: Boolean) = runBlocking<Unit> {
        val oldProgram = BasalProgram(listOf(BasalProgram.Segment(0, 48, 50)))
        val expectedProgram = BasalProgram(listOf(BasalProgram.Segment(0, 48, 100)))
        val previousOffset = -1
        val state = suspendedPodState(PodStatus.RUNNING_ABOVE_MIN_VOLUME).apply {
            podId = 12345L
            basalProgram = oldProgram
            timeZoneOffset = previousOffset
            increaseMessageSequenceNumber()
        }
        val driver = createPlugin(state)
        val profile = mock<PumpProfile>()
        whenever(profile.getBasalValues()).thenReturn(arrayOf(Profile.ProfileValue(0, 1.0)))
        whenever(pumpSync.expectedPumpState()).thenReturn(noRunningTempBasal())
        whenever(bleManager.connect()).thenReturn(Observable.empty())
        whenever(rh.gs(R.string.omnipod_5_error_setting_basal_profile_might_have_failed)).thenReturn("Basal profile uncertain")
        lateinit var write: O5PodStateManager.PendingDoseCommand
        whenever(bleManager.sendCommand(any(), eq(DefaultStatusResponse::class))).thenAnswer {
            when (val command = it.getArgument<Command>(0)) {
                is ProgramBasalCommand -> {
                    write = requireNotNull(state.pendingDoseCommand)
                    Observable.just<PodEvent>(PodEvent.CommandSendNotConfirmed(command))
                        .concatWith(Observable.error(MessageIOException("Lost basal profile reply")))
                }
                is GetStatusCommand -> {
                    val sequence = requireNotNull(write.sequenceNumber)
                    val reply = mock<DefaultStatusResponse>()
                    whenever(reply.podStatus).thenReturn(PodStatus.RUNNING_ABOVE_MIN_VOLUME)
                    whenever(reply.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)
                    val reportedSequence = if (sequenceMatches) sequence else ((sequence + 1) and 0xf).toShort()
                    whenever(reply.sequenceNumberOfLastProgrammingCommand).thenReturn(reportedSequence)
                    state.updateFromDefaultStatusResponse(reply)
                    // A cached status update on its own cannot stand in for a response to this read.
                    if (replies) Observable.just<PodEvent>(PodEvent.ResponseReceived(command, reply))
                    else Observable.empty<PodEvent>()
                }
                is ProgramAlertsCommand -> Observable.just<PodEvent>(PodEvent.ResponseReceived(command, mock<DefaultStatusResponse>()))
                else -> error("Unexpected command: $command")
            }
        }

        val result = driver.setNewBasalProfile(profile)

        inOrder(bleManager) {
            verify(bleManager).sendCommand(argThat<Command> { this is ProgramBasalCommand }, eq(DefaultStatusResponse::class))
            verify(bleManager).sendCommand(argThat<Command> { this is GetStatusCommand }, eq(DefaultStatusResponse::class))
        }
        val expectedOffset = TimeZone.getDefault().getOffset(write.startedAt)
        assertThat(write.requestedBasalProgram).isEqualTo(expectedProgram)
        assertThat(write.basalTimeZoneOffset).isEqualTo(expectedOffset)
        val confirmed = replies && sequenceMatches
        assertThat(result.success).isEqualTo(confirmed)
        assertThat(result.enacted).isEqualTo(confirmed)
        if (confirmed) {
            assertThat(state.basalProgram).isEqualTo(expectedProgram)
            assertThat(state.timeZoneOffset).isEqualTo(expectedOffset)
            assertThat(state.deliverySuspended).isFalse()
            assertThat(state.pendingDoseCommand).isNull()
        } else {
            assertThat(state.basalProgram).isEqualTo(oldProgram)
            assertThat(state.timeZoneOffset).isEqualTo(previousOffset)
            assertThat(state.pendingDoseCommand).isEqualTo(write)
            verify(notificationManager).post(NotificationId.FAILED_UPDATE_PROFILE, "Basal profile uncertain", sound = AlarmSound.BOLUS_ERROR)
        }
    }

    private fun suspendedPodState(status: PodStatus) =
        InMemoryO5PodStateManager().apply {
            ltk = byteArrayOf(1)
            activationProgress = ActivationProgress.COMPLETED
            val reply = mock<DefaultStatusResponse>()
            whenever(reply.podStatus).thenReturn(status)
            whenever(reply.deliveryStatus).thenReturn(DeliveryStatus.SUSPENDED)
            updateFromDefaultStatusResponse(reply)
            deliverySuspended = true
        }

    // -- alert config sync / suspend-alert silencing / basal-drift correction --------------
    // (the 3 previously-dead command classes wired this session)

    @Test
    fun `executeCustomCommand rejects CommandUpdateAlertConfiguration when settings already match`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.COMPLETED)
        // Every OmnipodBooleanPreferenceKey/OmnipodIntPreferenceKey read below is unstubbed on
        // the mock preferences, i.e. Mockito's false/0 defaults - matching this exactly proves
        // the comparison is real, not incidentally always-different.
        whenever(podStateManager.syncedAlertSettings).thenReturn(
            O5PodStateManager.SyncedAlertSettings(
                expirationReminderEnabled = false, expirationReminderHours = 0,
                expirationAlarmEnabled = false, expirationAlarmHours = 0,
                lowReservoirAlertEnabled = false, lowReservoirAlertUnits = 0
            )
        )

        val result = plugin.executeCustomCommand(CommandUpdateAlertConfiguration())

        assertThat(result!!.success).isTrue()
        assertThat(result.enacted).isFalse()
        verify(bleManager, never()).sendCommand(any(), any())
    }

    @Test
    fun `executeCustomCommand rejects CommandUpdateAlertConfiguration before activation completes`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.PRIME_COMPLETED)

        val result = plugin.executeCustomCommand(CommandUpdateAlertConfiguration())

        assertThat(result!!.success).isTrue()
        assertThat(result.enacted).isFalse()
        verify(bleManager, never()).sendCommand(any(), any())
    }

    @Test
    fun `executeCustomCommand pushes CommandUpdateAlertConfiguration when settings changed and records the sync`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.COMPLETED)
        whenever(podStateManager.syncedAlertSettings).thenReturn(null) // never synced
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(podStateManager.podLifeInHours).thenReturn(80.toShort())
        whenever(podStateManager.minutesSinceActivation).thenReturn(60.toShort())
        whenever(podStateManager.lastStatusResponseReceived).thenReturn(System.currentTimeMillis())
        whenever(bleManager.sendCommand(any(), any())).thenReturn(Observable.empty())

        val result = plugin.executeCustomCommand(CommandUpdateAlertConfiguration())

        assertThat(result!!.success).isTrue()
        assertThat(result.enacted).isTrue()
        verify(bleManager).sendCommand(any(), any())
        verify(podStateManager).syncedAlertSettings = any()
    }

    @Test
    fun `executeCustomCommand silences the pod for CommandDisableSuspendAlerts even when nothing is armed`() {
        // disableSuspendAlerts now always sends the silence command, the same as Dash - it no
        // longer skips when suspendAlertsEnabled is false, so a stuck SUSPEND_ENDED alert is
        // always cleared (see O5PumpPlugin.disableSuspendAlerts).
        whenever(podStateManager.suspendAlertsEnabled).thenReturn(false)
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(bleManager.sendCommand(any(), any())).thenReturn(Observable.empty())

        val result = plugin.executeCustomCommand(CommandDisableSuspendAlerts(rh))

        assertThat(result!!.success).isTrue()
        assertThat(result.enacted).isTrue()
        verify(bleManager).sendCommand(any(), any())
        verify(podStateManager).suspendAlertsEnabled = false
    }

    @Test
    fun `executeCustomCommand silences the pod for CommandDisableSuspendAlerts when armed`() {
        whenever(podStateManager.suspendAlertsEnabled).thenReturn(true)
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(bleManager.sendCommand(any(), any())).thenReturn(Observable.empty())

        val result = plugin.executeCustomCommand(CommandDisableSuspendAlerts(rh))

        assertThat(result!!.success).isTrue()
        assertThat(result.enacted).isTrue()
        verify(bleManager).sendCommand(any(), any())
        verify(podStateManager).suspendAlertsEnabled = false
    }

    @Test
    fun `executeCustomCommand rejects CommandDeliverBasalCorrection when drift compensation is disabled - the default`() {
        // config.isEnabled(ENABLE_OMNIPOD_DRIFT_COMPENSATION) is unstubbed - Mockito's false
        // default - proving this experimental feature stays off unless explicitly enabled.
        val result = plugin.executeCustomCommand(CommandDeliverBasalCorrection())

        assertThat(result!!.success).isTrue()
        assertThat(result.enacted).isFalse()
        verify(bleManager, never()).sendCommand(any(), any())
    }

    // -- checkPodFault: a real pod fault must produce a user-facing notification, not just -
    // -- silent internal state (the gap Dash didn't have but O5 originally did) ------------

    // The regression these guard: checkPodFault() used to start `alarmType ?: return`, but
    // alarmType is only ever set from an alarm-status response - which the pod sends solely when
    // asked, and which Session turns into a failed command whose response was then discarded. So
    // a faulted pod produced no notification at all. The trigger is now isPodKaput, refreshed by
    // every routine status poll. (isPodKaput is stubbed here because it is a default interface
    // getter that a mock bypasses; its derivation from podStatus is covered in
    // PersistedO5PodStateManagerTest.)

    @Test
    fun `a faulted pod is reported even when the fault code was never read`() {
        whenever(podStateManager.alarmSynced).thenReturn(false)
        whenever(podStateManager.isPodKaput).thenReturn(true)
        whenever(podStateManager.alarmType).thenReturn(null)
        whenever(podStateManager.podStatus).thenReturn(PodStatus.ALARM)
        whenever(podStateManager.podId).thenReturn(9999L)
        whenever(commandQueue.isCustomCommandInQueue(CommandDeactivatePod::class)).thenReturn(false)
        // The alarm-page read fails, as it does in the field when the pod has stopped responding.
        whenever(bleManager.sendCommand(any(), any())).thenReturn(Observable.error(RuntimeException("pod unreachable")))

        runBlocking {
            plugin.checkPodFault()

            verify(notificationManager).post(
                eq(NotificationId.OMNIPOD_POD_FAULT), any<String>(), level = any(), validMinutes = any(),
                sound = anyOrNull(), actions = any(), validityCheck = anyOrNull()
            )
            verify(pumpSync).insertAnnouncement(any<String>(), any<Long>(), eq(PumpType.OMNIPOD_5), eq("9999"))
        }
        verify(podStateManager).alarmSynced = true
    }

    @Test
    fun `a healthy pod is not reported`() {
        whenever(podStateManager.alarmSynced).thenReturn(false)
        whenever(podStateManager.isPodKaput).thenReturn(false)
        whenever(podStateManager.alarmType).thenReturn(null)

        runBlocking { plugin.checkPodFault() }

        verify(notificationManager, never()).post(
            any(), any<String>(), level = any(), validMinutes = any(),
            sound = anyOrNull(), actions = any(), validityCheck = anyOrNull()
        )
        verify(podStateManager, never()).alarmSynced = true
    }

    @Test
    fun `checkPodFault posts a notification and records an announcement on a new alarm`() {
        whenever(podStateManager.alarmSynced).thenReturn(false)
        whenever(podStateManager.alarmType).thenReturn(AlarmType.ALARM_OCCLUDED)
        whenever(commandQueue.isCustomCommandInQueue(CommandDeactivatePod::class)).thenReturn(false)
        whenever(podStateManager.podId).thenReturn(9999L)

        runBlocking {
            plugin.checkPodFault()

            verify(notificationManager).post(
                eq(NotificationId.OMNIPOD_POD_FAULT), any<String>(), level = any(), validMinutes = any(),
                sound = anyOrNull(), actions = any(), validityCheck = anyOrNull()
            )
            verify(pumpSync).insertAnnouncement(any<String>(), any<Long>(), eq(PumpType.OMNIPOD_5), eq("9999"))
        }
        verify(podStateManager).alarmSynced = true
    }

    @Test
    fun `checkPodFault is a no-op once the current alarm is already synced - not re-posted on every poll`() {
        whenever(podStateManager.alarmSynced).thenReturn(true)

        runBlocking { plugin.checkPodFault() }

        verify(notificationManager, never()).post(
            any(), any<String>(), level = any(), validMinutes = any(),
            sound = anyOrNull(), actions = any(), validityCheck = anyOrNull()
        )
    }

    @Test
    fun `checkPodFault is a no-op when there is no alarm`() {
        whenever(podStateManager.alarmSynced).thenReturn(false)
        whenever(podStateManager.alarmType).thenReturn(null)

        runBlocking { plugin.checkPodFault() }

        verify(notificationManager, never()).post(
            any(), any<String>(), level = any(), validMinutes = any(),
            sound = anyOrNull(), actions = any(), validityCheck = anyOrNull()
        )
        verify(podStateManager, never()).alarmSynced = any()
    }

    @Test
    fun `checkPodFault skips the notification but still records the announcement when deactivation is already queued`() {
        whenever(podStateManager.alarmSynced).thenReturn(false)
        whenever(podStateManager.alarmType).thenReturn(AlarmType.ALARM_OCCLUDED)
        whenever(commandQueue.isCustomCommandInQueue(CommandDeactivatePod::class)).thenReturn(true)
        whenever(podStateManager.podId).thenReturn(9999L)

        runBlocking {
            plugin.checkPodFault()

            verify(notificationManager, never()).post(
                any(), any<String>(), level = any(), validMinutes = any(),
                sound = anyOrNull(), actions = any(), validityCheck = anyOrNull()
            )
            verify(pumpSync).insertAnnouncement(any<String>(), any<Long>(), eq(PumpType.OMNIPOD_5), eq("9999"))
        }
        verify(podStateManager).alarmSynced = true
    }

    // -- reconcilePendingDose: deciding an uncertain dose from the pod's own sequence number -
    //
    // The pod reports the sequence number of the last programming command it accepted. Comparing
    // it against the number the dose was sent with is the only way to tell a bolus that completed
    // from one the pod never received - both look like "not currently bolusing" afterwards.
    // Mirrors OmnipodKit's PodCommsSession.recoverUnacknowledgedCommand.

    private fun pendingBolus(sequenceNumber: Short?) = O5PodStateManager.PendingDoseCommand(
        type = O5PodStateManager.PendingDoseType.BOLUS,
        requestedUnits = 3.0,
        bolusType = BS.Type.NORMAL,
        startedAt = 1_000L,
        sequenceNumber = sequenceNumber
    )

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `the first status after restart accounts for delivered bolus pulses`(stillRunning: Boolean) = runBlocking<Unit> {
        var savedState: String? = null
        whenever(preferences.put(eq(O5StringNonPreferenceKey.PodState), any())).thenAnswer {
            savedState = it.getArgument(1)
            Unit
        }
        whenever(preferences.getIfExists(O5StringNonPreferenceKey.PodState)).thenAnswer { savedState }
        whenever(preferences.get(O5StringNonPreferenceKey.PodState)).thenAnswer { savedState.orEmpty() }
        val cipher = mock<O5RegistrationCipher>()
        whenever(cipher.encrypt(any())).thenReturn("test-key")
        whenever(cipher.decrypt("test-key")).thenReturn(byteArrayOf(1))

        val baseline = DefaultStatusResponse("1D1800320000000463FF".hexToByteArray())
        val pending = pendingBolus(sequenceNumber = 4).copy(requestedUnits = 1.5, bolusStopSequences = listOf(5))
        PersistedO5PodStateManager(aapsLogger, preferences, cipher).apply {
            podId = 12345L
            ltk = byteArrayOf(1)
            activationProgress = ActivationProgress.COMPLETED
            cumulativeBolusPulsesDelivered = 0
            updateFromDefaultStatusResponse(baseline)
            pendingDoseCommand = pending
        }

        val restored = PersistedO5PodStateManager(aapsLogger, preferences, cipher)
        assertThat(restored.pendingDoseCommand).isEqualTo(pending)
        assertThat(restored.totalPulsesDelivered).isEqualTo(100.toShort())
        var reply = DefaultStatusResponse((if (stillRunning) "1D58003F2004000463FF" else "1D18003F2804000463FF").hexToByteArray())
        whenever(bleManager.connect()).thenReturn(Observable.empty())
        whenever(pumpSync.expectedPumpState()).thenReturn(noRunningTempBasal())
        whenever(bleManager.sendCommand(argThat<Command> { this is GetStatusCommand }, eq(DefaultStatusResponse::class))).thenAnswer {
            restored.updateFromDefaultStatusResponse(reply)
            Observable.just<PodEvent>(PodEvent.ResponseReceived(it.getArgument<Command>(0), reply))
        }

        val driver = createPlugin(restored)
        driver.getPumpStatus("First status after restart")

        assertThat(restored.totalPulsesDelivered).isEqualTo(126.toShort())
        assertThat(restored.cumulativeBolusPulsesDelivered).isEqualTo(26.toShort())
        assertThat(restored.basalPulsesDelivered).isEqualTo(100.toShort())
        if (stillRunning) {
            val saved = PersistedO5PodStateManager(aapsLogger, preferences, cipher)
            assertThat(saved.pendingDoseCommand?.accountedBolusPulses).isEqualTo(26)
            assertThat(saved.cumulativeBolusPulsesDelivered).isEqualTo(26.toShort())
            verify(pumpSync, never()).syncBolusWithPumpId(any<Long>(), any(), any(), any<Long>(), any(), any<String>())

            driver.getPumpStatus("Repeated active bolus reply")
            assertThat(restored.cumulativeBolusPulsesDelivered).isEqualTo(26.toShort())

            reply = DefaultStatusResponse("1D1800412000000463FF".hexToByteArray())
            driver.getPumpStatus("Bolus completion")
            assertThat(restored.cumulativeBolusPulsesDelivered).isEqualTo(30.toShort())
            assertThat(restored.basalPulsesDelivered).isEqualTo(100.toShort())
        }
        assertThat(restored.pendingDoseCommand).isNull()
        verify(pumpSync).syncBolusWithPumpId(
            eq(pending.startedAt), argThat<PumpInsulin> { kotlin.math.abs(cU - if (stillRunning) 1.5 else 1.3) < 1e-9 },
            eq(BS.Type.NORMAL), eq(pending.startedAt), eq(PumpType.OMNIPOD_5), eq("12345")
        )
        verify(bleManager, times(if (stillRunning) 3 else 1)).sendCommand(argThat<Command> { this is GetStatusCommand }, eq(DefaultStatusResponse::class))
    }

    @Test
    fun `an uncertain bolus the pod never received records no insulin`() {
        // The regression this whole change exists for. Sequence numbers disagree and the pod is
        // not bolusing, so the command never landed - crediting insulin here would inflate IOB.
        whenever(podStateManager.pendingDoseCommand).thenReturn(pendingBolus(sequenceNumber = 4))
        whenever(podStateManager.sequenceNumberOfLastProgrammingCommand).thenReturn(9)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)

        runBlocking {
            plugin.reconcilePendingDose()

            verify(pumpSync, never()).syncBolusWithPumpId(
                any<Long>(), any(), any(), any<Long>(), any(), any<String>()
            )
        }
        verify(podStateManager).pendingDoseCommand = null
    }

    @Test
    fun `an uncertain bolus the pod never received corrects conservative accounting to zero`() {
        whenever(podStateManager.pendingDoseCommand).thenReturn(
            pendingBolus(sequenceNumber = 4).copy(bolusRecordExpected = true)
        )
        whenever(podStateManager.sequenceNumberOfLastProgrammingCommand).thenReturn(9)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)
        whenever(podStateManager.podId).thenReturn(9999L)

        runBlocking {
            plugin.reconcilePendingDose()

            verify(pumpSync).syncBolusWithPumpId(
                eq(1_000L),
                argThat<PumpInsulin> { cU == 0.0 },
                eq(BS.Type.NORMAL),
                eq(1_000L),
                eq(PumpType.OMNIPOD_5),
                eq("9999")
            )
        }
        verify(podStateManager).pendingDoseCommand = null
    }

    @Test
    fun `an uncertain bolus the pod did receive is finalized`() {
        // Same observable delivery status as above - only the sequence number distinguishes them.
        whenever(podStateManager.pendingDoseCommand).thenReturn(pendingBolus(sequenceNumber = 9))
        whenever(podStateManager.sequenceNumberOfLastProgrammingCommand).thenReturn(9)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)
        whenever(podStateManager.bolusPulsesRemaining).thenReturn(0)
        whenever(podStateManager.lastBolusDeliveredUnits).thenReturn(null)
        whenever(podStateManager.podId).thenReturn(9999L)

        runBlocking {
            plugin.reconcilePendingDose()

            verify(pumpSync).syncBolusWithPumpId(
                any<Long>(), any(), any(), any<Long>(), eq(PumpType.OMNIPOD_5), eq("9999")
            )
        }
        verify(podStateManager).completeBolus(1_000L, 3.0, 3.0, 60)
    }

    @Test
    fun `a confirmed partial bolus updates accounting and cumulative pulses`() {
        whenever(podStateManager.pendingDoseCommand).thenReturn(pendingBolus(sequenceNumber = 9))
        whenever(podStateManager.sequenceNumberOfLastProgrammingCommand).thenReturn(9)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)
        whenever(podStateManager.bolusPulsesRemaining).thenReturn(40)
        whenever(podStateManager.lastBolusDeliveredUnits).thenReturn(null)
        whenever(podStateManager.cumulativeBolusPulsesDelivered).thenReturn(10)
        whenever(podStateManager.podId).thenReturn(9999L)

        runBlocking {
            plugin.reconcilePendingDose()

            verify(pumpSync).syncBolusWithPumpId(
                eq(1_000L),
                argThat<PumpInsulin> { cU == 1.0 },
                eq(BS.Type.NORMAL),
                eq(1_000L),
                eq(PumpType.OMNIPOD_5),
                eq("9999")
            )
        }
        verify(podStateManager).completeBolus(1_000L, 3.0, 1.0, 20)
    }

    @Test
    fun `a confirmed bolus remains unresolved when remaining pulses are unavailable`() {
        // No pulse count means we cannot say how much was given, so the dose has to stay pending.
        whenever(podStateManager.pendingDoseCommand).thenReturn(pendingBolus(sequenceNumber = 9))
        whenever(podStateManager.sequenceNumberOfLastProgrammingCommand).thenReturn(9)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)
        whenever(podStateManager.bolusPulsesRemaining).thenReturn(null)

        runBlocking {
            plugin.reconcilePendingDose()

            verify(pumpSync, never()).syncBolusWithPumpId(
                any<Long>(), any(), any(), any<Long>(), any(), any<String>()
            )
        }
        verify(podStateManager, never()).pendingDoseCommand = null
    }

    @Test
    fun `a still-running bolus is confirmed by delivery status even when the sequence disagrees`() {
        // The positive-observation fallback: the pod is actively bolusing, so it clearly got it.
        // Left pending here because the bolus has not finished yet.
        val pending = pendingBolus(sequenceNumber = 4)
        whenever(podStateManager.pendingDoseCommand).thenReturn(pending)
        whenever(podStateManager.sequenceNumberOfLastProgrammingCommand).thenReturn(9)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BOLUS_AND_BASAL_ACTIVE)

        runBlocking { plugin.reconcilePendingDose() }

        verify(podStateManager).pendingDoseCommand = pending.copy(confirmedByStatus = true)
    }

    @Test
    fun `sequence numbers are compared as 4 bits so a wrapped counter still matches`() {
        // msgSequenceNumber is a Byte that wraps at 16; the pod reports 4 bits. Comparing the
        // raw values would fail to match here and wrongly discard a delivered dose.
        whenever(podStateManager.pendingDoseCommand).thenReturn(pendingBolus(sequenceNumber = 0x1F))
        whenever(podStateManager.sequenceNumberOfLastProgrammingCommand).thenReturn(0x0F)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)
        whenever(podStateManager.bolusPulsesRemaining).thenReturn(0)
        whenever(podStateManager.lastBolusDeliveredUnits).thenReturn(null)
        whenever(podStateManager.podId).thenReturn(9999L)

        runBlocking {
            plugin.reconcilePendingDose()

            verify(pumpSync).syncBolusWithPumpId(
                any<Long>(), any(), any(), any<Long>(), eq(PumpType.OMNIPOD_5), eq("9999")
            )
        }
    }

    @Test
    fun `a pending dose restored without a sequence number falls back to the old resolution`() {
        // Migration case: state files written before the sequence number was recorded must not
        // have their dose silently discarded.
        whenever(podStateManager.pendingDoseCommand).thenReturn(pendingBolus(sequenceNumber = null))
        whenever(podStateManager.sequenceNumberOfLastProgrammingCommand).thenReturn(9)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)
        whenever(podStateManager.bolusPulsesRemaining).thenReturn(0)
        whenever(podStateManager.lastBolusDeliveredUnits).thenReturn(null)
        whenever(podStateManager.podId).thenReturn(9999L)

        runBlocking {
            plugin.reconcilePendingDose()

            verify(pumpSync).syncBolusWithPumpId(
                any<Long>(), any(), any(), any<Long>(), eq(PumpType.OMNIPOD_5), eq("9999")
            )
        }
    }

    @Test
    fun `an uncertain temp basal the pod never received is dropped without activating one`() {
        whenever(podStateManager.pendingDoseCommand).thenReturn(
            O5PodStateManager.PendingDoseCommand(
                type = O5PodStateManager.PendingDoseType.TEMP_BASAL_START,
                requestedRate = 0.5,
                requestedDurationMinutes = 30,
                startedAt = 1_000L,
                sequenceNumber = 4
            )
        )
        whenever(podStateManager.sequenceNumberOfLastProgrammingCommand).thenReturn(9)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)

        runBlocking { plugin.reconcilePendingDose() }

        verify(podStateManager).pendingDoseCommand = null
    }

    @ParameterizedTest
    @CsvSource("TEMP_BASAL_ACTIVE, 9", "BASAL_ACTIVE, 9", "BASAL_ACTIVE, 4")
    fun `a later status settles a lost temp basal start reply`(status: DeliveryStatus, lastSequence: Short) = runBlocking<Unit> {
        var pending: O5PodStateManager.PendingDoseCommand? = null
        whenever(podStateManager.pendingDoseCommand).thenAnswer { pending }
        doAnswer { pending = it.getArgument(0); Unit }.whenever(podStateManager).pendingDoseCommand = anyOrNull()
        stubStatusPoll(DeliveryStatus.BASAL_ACTIVE, reply = false)
        whenever(podStateManager.msgSequenceNumber).thenReturn(4)
        whenever(pumpSync.expectedPumpState()).thenReturn(noRunningTempBasal())
        whenever(rh.gs(R.string.omnipod_5_error_setting_temp_basal_might_have_failed)).thenReturn("Temp basal uncertain")
        whenever(bleManager.sendCommand(argThat<Command> { this is ProgramTempBasalCommand }, eq(DefaultStatusResponse::class))).thenAnswer {
            Observable.just<PodEvent>(PodEvent.CommandSendNotConfirmed(it.getArgument(0)))
                .concatWith(Observable.error(MessageIOException("Lost temp basal reply")))
        }

        val type = PumpSync.TemporaryBasalType.SUPERBOLUS
        val result = plugin.setTempBasalAbsolute(0.38, 30, false, type)

        assertThat(result.success).isFalse()
        val startedAt = requireNotNull(pending).startedAt
        verify(pumpSync, never()).syncTemporaryBasalWithPumpId(any(), any(), any(), any(), any(), any(), any(), any())

        // A different programming sequence can be reported even while the temp basal is running.
        stubStatusPoll(status)
        whenever(podStateManager.sequenceNumberOfLastProgrammingCommand).thenReturn(lastSequence)
        plugin.getPumpStatus("Recover temp basal")
        plugin.getPumpStatus("Check that recovery is not repeated")

        assertThat(pending).isNull()
        if (status.tempBasalActive()) {
            verify(pumpSync).syncTemporaryBasalWithPumpId(
                eq(startedAt), argThat { cU == 0.35 }, eq(1_800_000L), eq(true),
                eq(type), eq(startedAt), eq(PumpType.OMNIPOD_5), eq("12345")
            )
            verify(podStateManager).activeTempBasalStartTime = startedAt
            verify(podStateManager).activeTempBasalRate = 0.35
            verify(podStateManager).activeTempBasalDurationMinutes = 30
            verify(notificationManager).dismiss(NotificationId.OMNIPOD_TBR_ALERTS)
        } else {
            verify(pumpSync, never()).syncTemporaryBasalWithPumpId(any(), any(), any(), any(), any(), any(), any(), any())
            verify(podStateManager, never()).activeTempBasalRate = anyOrNull()
        }
    }

    @ParameterizedTest
    @CsvSource("TEMP_BASAL_ACTIVE, true", "BASAL_ACTIVE, true", "TEMP_BASAL_ACTIVE, false")
    fun `a lost temp basal start reply checks status before returning`(status: DeliveryStatus, replies: Boolean) = runBlocking<Unit> {
        var pending: O5PodStateManager.PendingDoseCommand? = null
        var startedAt: Long? = null
        whenever(podStateManager.pendingDoseCommand).thenAnswer { pending }
        doAnswer {
            pending = it.getArgument(0)
            pending?.let { dose -> startedAt = dose.startedAt }
            Unit
        }.whenever(podStateManager).pendingDoseCommand = anyOrNull()
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(podStateManager.msgSequenceNumber).thenReturn(4)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)
        whenever(bleManager.connect()).thenReturn(Observable.empty())
        whenever(rh.gs(R.string.omnipod_5_error_setting_temp_basal_might_have_failed)).thenReturn("Temp basal uncertain")
        whenever(bleManager.sendCommand(any(), eq(DefaultStatusResponse::class))).thenAnswer {
            when (val command = it.getArgument<Command>(0)) {
                is ProgramTempBasalCommand -> Observable.just<PodEvent>(PodEvent.CommandSendNotConfirmed(command))
                    .concatWith(Observable.error(MessageIOException("Lost temp basal reply")))
                is GetStatusCommand -> Observable.defer {
                    // Even if cached state says a temp basal is active, recovery requires a fresh reply.
                    whenever(podStateManager.deliveryStatus).thenReturn(status)
                    whenever(podStateManager.sequenceNumberOfLastProgrammingCommand).thenReturn(9)
                    if (replies) Observable.just<PodEvent>(PodEvent.ResponseReceived(command, mock<DefaultStatusResponse>()))
                    else Observable.empty()
                }
                else -> error("Unexpected command: $command")
            }
        }

        val type = PumpSync.TemporaryBasalType.SUPERBOLUS
        val before = System.currentTimeMillis()
        val result = plugin.setTempBasalAbsolute(0.38, 30, false, type)
        val after = System.currentTimeMillis()

        inOrder(bleManager) {
            verify(bleManager).sendCommand(argThat<Command> { this is ProgramTempBasalCommand }, eq(DefaultStatusResponse::class))
            verify(bleManager).sendCommand(argThat<Command> { this is GetStatusCommand }, eq(DefaultStatusResponse::class))
        }
        val confirmed = replies && status.tempBasalActive()
        assertThat(result.success).isEqualTo(confirmed)
        assertThat(result.enacted).isEqualTo(confirmed)
        if (confirmed) {
            val timestamp = requireNotNull(startedAt)
            assertThat(timestamp).isAtLeast(before)
            assertThat(timestamp).isAtMost(after)
            assertThat(result.absolute).isEqualTo(0.35)
            assertThat(result.duration).isEqualTo(30)
            verify(pumpSync).syncTemporaryBasalWithPumpId(
                eq(timestamp), argThat { cU == 0.35 }, eq(1_800_000L), eq(true),
                eq(type), eq(timestamp), eq(PumpType.OMNIPOD_5), eq("12345")
            )
            verify(podStateManager).activeTempBasalRate = 0.35
        } else {
            verify(pumpSync, never()).syncTemporaryBasalWithPumpId(any(), any(), any(), any(), any(), any(), any(), any())
            verify(podStateManager, never()).activeTempBasalRate = anyOrNull()
        }
        if (replies) {
            assertThat(pending).isNull()
            verify(notificationManager, never()).post(NotificationId.OMNIPOD_TBR_ALERTS, "Temp basal uncertain", sound = AlarmSound.BOLUS_ERROR)
        } else {
            assertThat(pending?.type).isEqualTo(O5PodStateManager.PendingDoseType.TEMP_BASAL_START)
            verify(notificationManager).post(NotificationId.OMNIPOD_TBR_ALERTS, "Temp basal uncertain", sound = AlarmSound.BOLUS_ERROR)
        }
    }

    @Test
    fun `reconcile is a no-op when nothing is pending`() {
        whenever(podStateManager.pendingDoseCommand).thenReturn(null)

        runBlocking { plugin.reconcilePendingDose() }

        verify(podStateManager, never()).pendingDoseCommand = anyOrNull()
    }

    // -- the stacking guard: never send a dose on top of one whose outcome is still unknown ---
    //
    // Mirrors OmnipodKit's tryToResolvePendingCommand: read status first and only refuse if the
    // earlier dose is *still* undecided afterwards, so the common "pod is back" case proceeds.

    @Test
    fun `a temp basal is refused while an earlier dose stays unresolved`() {
        whenever(podStateManager.ltk).thenReturn(ByteArray(16))
        whenever(podStateManager.podId).thenReturn(12345L)
        // Never resolves: the pod keeps reporting a sequence that does not match.
        whenever(podStateManager.pendingDoseCommand).thenReturn(pendingBolus(sequenceNumber = 4))
        whenever(podStateManager.sequenceNumberOfLastProgrammingCommand).thenReturn(9)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BOLUS_AND_BASAL_ACTIVE)
        whenever(bleManager.sendCommand(any(), any())).thenReturn(Observable.empty())

        val result = runBlocking {
            plugin.setTempBasalAbsolute(1.0, 30, false, PumpSync.TemporaryBasalType.NORMAL)
        }

        assertThat(result.success).isFalse()
        assertThat(result.enacted).isFalse()
    }

    @Test
    fun `a test beep does not overwrite the sequence of a pending dose`() {
        whenever(podStateManager.pendingDoseCommand).thenReturn(pendingBolus(sequenceNumber = 4))
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(bleManager.connect()).thenReturn(Observable.empty())
        whenever(bleManager.sendCommand(any(), any())).thenReturn(Observable.error(IllegalStateException("Lost status")))

        assertThat(plugin.executeCustomCommand(CommandPlayTestBeep()).success).isFalse()

        verify(bleManager).sendCommand(argThat<Command> { this is GetStatusCommand }, eq(DefaultStatusResponse::class))
        verify(bleManager, never()).sendCommand(argThat<Command> { this is ProgramBeepsCommand }, any())
    }

    @Test
    fun `a stop sequence from a previous attempt settles the stopped bolus`() = runBlocking {
        whenever(podStateManager.pendingDoseCommand).thenReturn(
            pendingBolus(sequenceNumber = 4).copy(bolusStopSequences = listOf(9, 12))
        )
        whenever(podStateManager.sequenceNumberOfLastProgrammingCommand).thenReturn(9)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)
        whenever(podStateManager.bolusPulsesRemaining).thenReturn(40)
        whenever(podStateManager.podId).thenReturn(9999L)

        plugin.reconcilePendingDose()

        verify(podStateManager).completeBolus(1_000L, 3.0, 1.0, 20)
    }

    @Test
    fun `a stopped bolus settles from the stop reply after the bolus reply and status are lost`() = runBlocking {
        var pending: O5PodStateManager.PendingDoseCommand? = null
        var lastSequence: Short? = null
        var nextSequence: Byte = 4
        var remaining: Short? = null
        val sent = mutableListOf<Command>()
        whenever(podStateManager.pendingDoseCommand).thenAnswer { pending }
        doAnswer { pending = it.getArgument(0); Unit }.whenever(podStateManager).pendingDoseCommand = anyOrNull()
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(podStateManager.msgSequenceNumber).thenAnswer { nextSequence }
        whenever(podStateManager.sequenceNumberOfLastProgrammingCommand).thenAnswer { lastSequence }
        whenever(podStateManager.bolusPulsesRemaining).thenAnswer { remaining }
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)
        whenever(podStateManager.reservoirPulsesRemaining).thenReturn(250)
        whenever(bleManager.connect()).thenReturn(Observable.empty())
        val status = mock<DefaultStatusResponse>()
        whenever(bleManager.sendCommand(any(), any())).thenAnswer {
            val command = it.getArgument<Command>(0)
            sent += command
            when (command) {
                is ProgramBolusCommand -> Observable.defer {
                    plugin.stopBolusDelivering()
                    nextSequence = 9
                    Observable.just<PodEvent>(PodEvent.CommandSendNotConfirmed(command))
                        .concatWith(Observable.error(IllegalStateException("Lost bolus reply")))
                }
                is GetStatusCommand -> Observable.error<PodEvent>(IllegalStateException("Lost status reply"))
                is StopDeliveryCommand -> Observable.defer {
                    lastSequence = 9
                    remaining = 40
                    Observable.just<PodEvent>(PodEvent.ResponseReceived(command, status))
                }
                else -> error("Unexpected command")
            }
        }
        doAnswer { pending = null; Unit }.whenever(podStateManager).completeBolus(any(), any(), any(), anyOrNull())

        plugin.deliverTreatment(DetailedBolusInfo().also { it.insulin = 3.0 })

        assertThat(sent.map { it.javaClass }).containsExactly(
            ProgramBolusCommand::class.java, GetStatusCommand::class.java, StopDeliveryCommand::class.java
        ).inOrder()
        verify(podStateManager).completeBolus(any(), eq(3.0), eq(1.0), eq(20.toShort()))
        assertThat(pending).isNull()
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `a basal correction leaves the next bolus and its progress alone`(stopCorrection: Boolean) = runBlocking<Unit> {
        var pending: O5PodStateManager.PendingDoseCommand? = null
        var remainingPulses: Short = 0
        val sent = mutableListOf<Command>()
        whenever(config.isEnabled(ExternalOptions.ENABLE_OMNIPOD_DRIFT_COMPENSATION)).thenReturn(true)
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.COMPLETED)
        whenever(podStateManager.basalExpected).thenReturn(0.05)
        whenever(podStateManager.activeTempBasalRate).thenReturn(null)
        whenever(podStateManager.lastBasalCorrectionTime).thenReturn(null)
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(podStateManager.reservoirPulsesRemaining).thenReturn(250)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)
        whenever(podStateManager.bolusPulsesRemaining).thenAnswer { remainingPulses }
        whenever(podStateManager.pendingDoseCommand).thenAnswer { pending }
        doAnswer { pending = it.getArgument(0); Unit }.whenever(podStateManager).pendingDoseCommand = anyOrNull()
        doAnswer { pending = null; Unit }.whenever(podStateManager).completeBolus(any(), any(), any(), anyOrNull())
        whenever(bleManager.connect()).thenReturn(Observable.empty())
        val status = mock<DefaultStatusResponse>()
        whenever(bleManager.sendCommand(any(), any())).thenAnswer {
            val command = it.getArgument<Command>(0)
            Observable.defer {
                sent += command
                when (command) {
                    is ProgramBolusCommand -> {
                        remainingPulses = 1
                        if (stopCorrection && requireNotNull(pending).isBasalCorrection) plugin.stopBolusDelivering()
                    }
                    is GetStatusCommand -> remainingPulses = 0
                    is StopDeliveryCommand -> Unit
                    else -> error("Unexpected command: $command")
                }
                Observable.just<PodEvent>(PodEvent.CommandSent(command), PodEvent.ResponseReceived(command, status))
            }
        }

        val correction = plugin.executeCustomCommand(CommandDeliverBasalCorrection())
        assertThat(correction.success).isTrue()
        assertThat(correction.bolusDelivered).isEqualTo(if (stopCorrection) 0.0 else 0.05)
        verifyNoInteractions(bolusProgressData)
        assertThat(pending).isNull()
        assertThat(sent.count { it is StopDeliveryCommand }).isEqualTo(if (stopCorrection) 1 else 0)

        val bolus = plugin.deliverTreatment(DetailedBolusInfo().also { it.insulin = 0.05; it.bolusType = BS.Type.NORMAL })

        assertThat(bolus.success).isTrue()
        assertThat(bolus.bolusDelivered).isEqualTo(0.05)
        assertThat(sent.map { it.javaClass }).containsExactly(
            ProgramBolusCommand::class.java,
            if (stopCorrection) StopDeliveryCommand::class.java else GetStatusCommand::class.java,
            ProgramBolusCommand::class.java, GetStatusCommand::class.java
        ).inOrder()
    }

    @Test
    fun `a lost bolus reply and unanswered status leave the dose pending and alert`() = runBlocking {
        checkLostBolusReply(statusAnswers = false)
    }

    @Test
    fun `a sub-pulse bolus is rejected before sending or recording a dose`() = runBlocking<Unit> {
        whenever(rh.gs(R.string.omnipod_5_error_bolus_too_small)).thenReturn("Too small")
        whenever(podStateManager.reservoirPulsesRemaining).thenReturn(250)

        val result = plugin.deliverTreatment(DetailedBolusInfo().also { it.insulin = 0.03 })

        assertThat(result.success).isFalse()
        assertThat(result.enacted).isFalse()
        assertThat(result.bolusDelivered).isEqualTo(0.0)
        assertThat(result.comment).isEqualTo("Too small")
        verify(bleManager, never()).sendCommand(any(), any())
        verify(podStateManager, never()).pendingDoseCommand = anyOrNull()
        verify(pumpSync, never()).syncBolusWithPumpId(any<Long>(), any(), any(), any<Long>(), any(), any<String>())
    }

    @ParameterizedTest
    @CsvSource("3.0, 3.0", "0.15, 0.15", "0.38, 0.35")
    fun `a lost bolus reply is settled and records the floored command amount`(requested: Double, expected: Double) = runBlocking {
        checkLostBolusReply(statusAnswers = true, requested = requested, expected = expected)
    }

    private suspend fun checkLostBolusReply(statusAnswers: Boolean, requested: Double = 3.0, expected: Double = 3.0) {
        var pending: O5PodStateManager.PendingDoseCommand? = null
        var completedAt: Long? = null
        var delivered: Double? = null
        var statusRead = false
        whenever(podStateManager.pendingDoseCommand).thenAnswer { pending }
        doAnswer { pending = it.getArgument(0); Unit }.whenever(podStateManager).pendingDoseCommand = anyOrNull()
        doAnswer {
            completedAt = it.getArgument(0)
            delivered = it.getArgument(2)
            pending = null
            Unit
        }.whenever(podStateManager).completeBolus(any(), any(), any(), anyOrNull())
        whenever(podStateManager.lastBolusStartTime).thenAnswer { completedAt }
        whenever(podStateManager.lastBolusDeliveredUnits).thenAnswer { delivered }
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(podStateManager.msgSequenceNumber).thenReturn(4)
        whenever(podStateManager.sequenceNumberOfLastProgrammingCommand).thenAnswer { if (statusRead && statusAnswers) 4.toShort() else null }
        whenever(podStateManager.bolusPulsesRemaining).thenAnswer { if (statusRead && statusAnswers) 0.toShort() else null }
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)
        whenever(podStateManager.reservoirPulsesRemaining).thenReturn(250)
        whenever(bleManager.connect()).thenReturn(Observable.empty())
        whenever(rh.gs(R.string.omnipod_5_error_bolus_delivery_status_uncertain)).thenReturn("Delivery uncertain")
        val status = mock<DefaultStatusResponse>()
        whenever(bleManager.sendCommand(any(), any())).thenAnswer {
            when (val command = it.getArgument<Command>(0)) {
                is ProgramBolusCommand -> Observable.just<PodEvent>(PodEvent.CommandSendNotConfirmed(command))
                    .concatWith(Observable.error(IllegalStateException("Lost bolus reply")))
                is GetStatusCommand -> {
                    statusRead = true
                    if (statusAnswers) Observable.just<PodEvent>(PodEvent.ResponseReceived(command, status))
                    else Observable.error<PodEvent>(IllegalStateException("Lost status reply"))
                }
                else -> error("Unexpected command")
            }
        }

        val before = System.currentTimeMillis()
        val result = plugin.deliverTreatment(DetailedBolusInfo().also { it.insulin = requested; it.bolusType = BS.Type.NORMAL })
        val after = System.currentTimeMillis()

        verify(bleManager).sendCommand(argThat<Command> { this is GetStatusCommand }, eq(DefaultStatusResponse::class))
        assertThat(result.success).isEqualTo(statusAnswers)
        assertThat(result.enacted).isEqualTo(statusAnswers)
        if (statusAnswers) {
            assertThat(result.bolusDelivered).isEqualTo(expected)
            val expectedCommand = ProgramBolusCommand.Builder()
                .setUniqueId(12345)
                .setSequenceNumber(4)
                .setNonce(O5_FIXED_NONCE)
                .setNumberOfUnits(expected)
                .setDelayBetweenPulsesInEighthSeconds(16)
                .setProgramReminder(ProgramReminder(atStart = false, atEnd = false, atInterval = 0))
                .setO5BolusInfo(mealUnits = 0.0, correctionUnits = expected)
                .build()
            verify(bleManager).sendCommand(argThat<Command> {
                this is ProgramBolusCommand && encoded.contentEquals(expectedCommand.encoded)
            }, eq(DefaultStatusResponse::class))
            verify(podStateManager).pendingDoseCommand = argThat { requestedUnits == expected && !bolusRecordExpected }
            val timestamps = argumentCaptor<Long>()
            val pumpIds = argumentCaptor<Long>()
            verify(pumpSync, atLeast(1)).syncBolusWithPumpId(
                timestamps.capture(), eq(PumpInsulin(expected)), eq(BS.Type.NORMAL), pumpIds.capture(), eq(PumpType.OMNIPOD_5), any<String>()
            )
            assertThat(pumpIds.allValues).containsExactlyElementsIn(timestamps.allValues).inOrder()
            pumpIds.allValues.forEach { id ->
                assertThat(id).isAtLeast(before)
                assertThat(id).isAtMost(after)
            }
            assertThat(pending).isNull()
            verify(notificationManager, never()).post(NotificationId.OMNIPOD_POD_FAULT, "Delivery uncertain", sound = AlarmSound.BOLUS_ERROR)
        } else {
            assertThat(result.comment).isEqualTo("Delivery uncertain")
            assertThat(pending?.bolusRecordExpected).isTrue()
            verify(notificationManager).post(NotificationId.OMNIPOD_POD_FAULT, "Delivery uncertain", sound = AlarmSound.BOLUS_ERROR)
        }
    }

    @Test
    fun `a lost temp basal cancel reply reads fresh status before reporting success`() = runBlocking {
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.TEMP_BASAL_ACTIVE)
        whenever(bleManager.connect()).thenReturn(Observable.empty())
        val status = mock<DefaultStatusResponse>()
        whenever(bleManager.sendCommand(any(), any())).thenAnswer {
            when (val command = it.getArgument<Command>(0)) {
                is StopDeliveryCommand -> Observable.error<PodEvent>(IllegalStateException("Lost reply"))
                is GetStatusCommand -> Observable.defer {
                    whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)
                    Observable.just<PodEvent>(PodEvent.ResponseReceived(command, status))
                }
                else -> error("Unexpected command")
            }
        }

        val result = plugin.cancelTempBasal(enforceNew = false)

        assertThat(result.success).isTrue()
        assertThat(result.enacted).isTrue()
        verify(podStateManager).pendingDoseCommand = null
    }

    @Test
    fun `a bolus is refused while an earlier dose stays unresolved and no insulin is reported`() {
        whenever(podStateManager.ltk).thenReturn(ByteArray(16))
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(podStateManager.pendingDoseCommand).thenReturn(pendingBolus(sequenceNumber = 4))
        whenever(podStateManager.sequenceNumberOfLastProgrammingCommand).thenReturn(9)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BOLUS_AND_BASAL_ACTIVE)
        whenever(bleManager.sendCommand(any(), any())).thenReturn(Observable.empty())

        val result = runBlocking {
            plugin.deliverTreatment(DetailedBolusInfo().also { it.insulin = 2.0; it.carbs = 0.0 })
        }

        assertThat(result.success).isFalse()
        assertThat(result.enacted).isFalse()
        assertThat(result.bolusDelivered).isEqualTo(0.0)
    }

    @Test
    fun `the guard lets a command through once the status read settles the earlier dose`() {
        // The pod is reachable again and its sequence number matches, so the pending dose
        // resolves and the new command must not be blocked. Modelled by the state manager
        // reporting a pending dose first and null after reconciliation clears it.
        whenever(podStateManager.ltk).thenReturn(ByteArray(16))
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(podStateManager.pendingDoseCommand)
            .thenReturn(pendingBolus(sequenceNumber = 9))
            .thenReturn(null)
        whenever(podStateManager.sequenceNumberOfLastProgrammingCommand).thenReturn(9)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BOLUS_AND_BASAL_ACTIVE)
        whenever(bleManager.sendCommand(any(), any())).thenReturn(Observable.empty())
        // The status read reconnects first (see O5PumpPlugin.ensureConnected).
        whenever(bleManager.connect()).thenReturn(Observable.empty())

        runBlocking { plugin.setTempBasalAbsolute(1.0, 30, false, PumpSync.TemporaryBasalType.NORMAL) }

        // A status read plus the temp basal itself - not refused before reaching the pod.
        verify(bleManager, atLeast(2)).sendCommand(any(), any())
    }

    @Test
    fun `a status read reconnects first, so it cannot fail on a link the pod has dropped`() {
        // The pod routinely drops the BLE link during a long bolus, and sendCommand does not
        // connect on its own - without the reconnect a cancel or status poll fails and the
        // bolus keeps running. connect() is a no-op when the session is still up.
        whenever(podStateManager.ltk).thenReturn(ByteArray(16))
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(podStateManager.pendingDoseCommand)
            .thenReturn(pendingBolus(sequenceNumber = 9))
            .thenReturn(null)
        whenever(podStateManager.sequenceNumberOfLastProgrammingCommand).thenReturn(9)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BOLUS_AND_BASAL_ACTIVE)
        whenever(bleManager.sendCommand(any(), any())).thenReturn(Observable.empty())
        whenever(bleManager.connect()).thenReturn(Observable.empty())

        runBlocking { plugin.setTempBasalAbsolute(1.0, 30, false, PumpSync.TemporaryBasalType.NORMAL) }

        verify(bleManager, atLeast(1)).connect()
    }

    @Test
    fun `a failed status read on a sequence collision leaves the bolus unsent and unrecorded`() = runBlocking<Unit> {
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(podStateManager.msgSequenceNumber).thenReturn(0x24.toByte())
        whenever(podStateManager.sequenceNumberOfLastProgrammingCommand).thenReturn(4.toShort())
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)
        whenever(podStateManager.reservoirPulsesRemaining).thenReturn(800)
        whenever(bleManager.connect()).thenReturn(Observable.empty())
        whenever(rh.gs(app.aaps.core.ui.R.string.pump_unreachable)).thenReturn("Pump unreachable")
        whenever(bleManager.sendCommand(argThat<Command> { this is GetStatusCommand }, eq(DefaultStatusResponse::class)))
            .thenReturn(Observable.error(IllegalStateException("Lost status reply")))

        val result = plugin.deliverTreatment(DetailedBolusInfo().also { it.insulin = 1.0 })

        assertThat(result.success).isFalse()
        assertThat(result.enacted).isFalse()
        assertThat(result.bolusDelivered).isEqualTo(0.0)
        verify(bleManager).sendCommand(argThat<Command> { this is GetStatusCommand }, eq(DefaultStatusResponse::class))
        verify(bleManager, never()).sendCommand(argThat<Command> { this is ProgramBolusCommand }, any())
        verify(podStateManager, never()).pendingDoseCommand = anyOrNull()
        verify(pumpSync, never()).syncBolusWithPumpId(any<Long>(), any(), any(), any<Long>(), any(), any<String>())
    }

    @ParameterizedTest
    @CsvSource("0.15, 0.15", "0.38, 0.35")
    fun `temp basal command and records use the same floored rate`(requested: Double, expected: Double) = runBlocking<Unit> {
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)
        whenever(podStateManager.msgSequenceNumber).thenReturn(4)
        whenever(bleManager.sendCommand(any(), eq(DefaultStatusResponse::class))).thenAnswer {
            Observable.just<PodEvent>(PodEvent.ResponseReceived(it.getArgument(0), mock<DefaultStatusResponse>()))
        }

        val result = plugin.setTempBasalAbsolute(requested, 30, false, PumpSync.TemporaryBasalType.NORMAL)

        assertThat(result.success).isTrue()
        assertThat(result.absolute).isEqualTo(expected)
        val expectedCommand = ProgramTempBasalCommand.Builder()
            .setUniqueId(12345)
            .setSequenceNumber(4)
            .setNonce(O5_FIXED_NONCE)
            .setProgramReminder(ProgramReminder(atStart = false, atEnd = false, atInterval = 0))
            .setRateInUnitsPerHour(expected)
            .setDurationInMinutes(30)
            .build()
        verify(bleManager).sendCommand(argThat<Command> {
            this is ProgramTempBasalCommand && encoded.contentEquals(expectedCommand.encoded)
        }, eq(DefaultStatusResponse::class))
        verify(podStateManager).pendingDoseCommand = argThat { requestedRate == expected }
        verify(podStateManager).activeTempBasalRate = expected
        verify(pumpSync).syncTemporaryBasalWithPumpId(
            any(), argThat { cU == expected }, any(), eq(true),
            eq(PumpSync.TemporaryBasalType.NORMAL), any(), eq(PumpType.OMNIPOD_5), any()
        )
    }

    @Test
    fun `a temp basal reply refreshes the reservoir and last connection without a status read`() = runBlocking<Unit> {
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)
        val reply = mock<DefaultStatusResponse>()
        whenever(bleManager.sendCommand(any(), eq(DefaultStatusResponse::class))).thenAnswer {
            val command = it.getArgument<Command>(0)
            check(command is ProgramTempBasalCommand)
            Observable.defer {
                whenever(podStateManager.reservoirPulsesRemaining).thenReturn(800)
                whenever(podStateManager.lastStatusResponseReceived).thenReturn(12_345L)
                Observable.just<PodEvent>(PodEvent.ResponseReceived(command, reply))
            }
        }
        assertThat(plugin.lastDataTime.value).isEqualTo(0L)

        val result = plugin.setTempBasalAbsolute(0.5, 30, false, PumpSync.TemporaryBasalType.NORMAL)

        assertThat(result.success).isTrue()
        assertThat(plugin.reservoirLevel.value.cU).isEqualTo(40.0)
        assertThat(plugin.lastDataTime.value).isEqualTo(12_345L)
        verify(bleManager, times(1)).sendCommand(any(), any())
    }

    @Test
    fun `nothing pending means no extra status read before a dose`() {
        whenever(podStateManager.ltk).thenReturn(ByteArray(16))
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(podStateManager.pendingDoseCommand).thenReturn(null)
        whenever(podStateManager.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)
        whenever(bleManager.sendCommand(any(), any())).thenReturn(Observable.empty())

        runBlocking { plugin.setTempBasalAbsolute(1.0, 30, false, PumpSync.TemporaryBasalType.NORMAL) }

        // Only the temp basal command itself, no resolution round trip.
        verify(bleManager, times(1)).sendCommand(any(), any())
    }

    // -- pump readiness and standing warnings ---------------------------------------------------

    @Test
    fun `isInitialized goes false once the pod has stopped for good`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.COMPLETED)
        whenever(podStateManager.isPodKaput).thenReturn(true)

        assertThat(plugin.isInitialized()).isFalse()
    }

    @Test
    fun `isInitialized stays true for a running pod`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.COMPLETED)
        whenever(podStateManager.isPodKaput).thenReturn(false)

        assertThat(plugin.isInitialized()).isTrue()
    }

    @Test
    fun `missing certificate alert clears once the paired controller credential is installed`() {
        val controllerId = 0x1234ABL
        val alert = NotificationId.OMNIPOD_5_CERTIFICATE_MISSING
        whenever(podStateManager.controllerId).thenReturn(controllerId)
        whenever(podStateManager.podId).thenReturn(0x1234ACL)
        whenever(podStateManager.ltk).thenReturn(ByteArray(16))
        val credential = O5RegistrationData(controllerId, "", "", "", "")

        try {
            plugin.updateMissingCertificateAlert()
            verify(notificationManager).post(
                eq(alert),
                eq(TextRef.AndroidRes(R.string.omnipod_5_alert_certificate_missing, listOf("0x001234AB"))),
                level = eq(alert.defaultLevel),
                validMinutes = eq(0),
                date = any(),
                validTo = eq(0L),
                sound = anyOrNull(),
                actions = any(),
                validityCheck = anyOrNull()
            )

            O5RegistrationData.install(credential)
            plugin.updateMissingCertificateAlert()
            verify(notificationManager).dismiss(alert)
        } finally {
            O5RegistrationData.remove(controllerId)
        }
    }

    @Test
    fun `updatePodWarnings reports that there is no pod to dose with`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.NOT_STARTED)

        plugin.updatePodWarnings()

        verify(notificationManager).post(
            eq(NotificationId.OMNIPOD_POD_NOT_ATTACHED), any<String>(), level = any(), validMinutes = any(),
            sound = anyOrNull(), actions = any(), validityCheck = anyOrNull()
        )
        verify(notificationManager).dismiss(NotificationId.OMNIPOD_POD_SUSPENDED)
    }

    @Test
    fun `updatePodWarnings reports suspended delivery and takes it back once delivery resumes`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.COMPLETED)
        whenever(podStateManager.isPodKaput).thenReturn(false)
        whenever(podStateManager.sameTimeZone).thenReturn(true)
        whenever(podStateManager.deliverySuspended).thenReturn(true)

        plugin.updatePodWarnings()
        verify(notificationManager).post(
            eq(NotificationId.OMNIPOD_POD_SUSPENDED), any<String>(), level = any(), validMinutes = any(),
            sound = anyOrNull(), actions = any(), validityCheck = anyOrNull()
        )

        whenever(podStateManager.deliverySuspended).thenReturn(false)
        plugin.nextPodWarningCheckForTest = 0L
        plugin.updatePodWarnings()

        verify(notificationManager).dismiss(NotificationId.OMNIPOD_POD_SUSPENDED)
    }

    @Test
    fun `updatePodWarnings reports a pod left in another time zone`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.COMPLETED)
        whenever(podStateManager.isPodKaput).thenReturn(false)
        whenever(podStateManager.deliverySuspended).thenReturn(false)
        // sameTimeZone is a default interface getter, so a mock answers false unless stubbed -
        // which is the case under test here anyway.
        whenever(podStateManager.sameTimeZone).thenReturn(false)

        plugin.updatePodWarnings()

        verify(notificationManager).post(
            eq(NotificationId.OMNIPOD_TIME_OUT_OF_SYNC), any<String>(), level = any(), validMinutes = any(),
            sound = anyOrNull(), actions = any(), validityCheck = anyOrNull()
        )
    }

    @Test
    fun `updatePodWarnings does not re-check before its interval has passed`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.NOT_STARTED)

        plugin.updatePodWarnings()
        plugin.updatePodWarnings()

        verify(notificationManager, times(1)).post(
            eq(NotificationId.OMNIPOD_POD_NOT_ATTACHED), any<String>(), level = any(), validMinutes = any(),
            sound = anyOrNull(), actions = any(), validityCheck = anyOrNull()
        )
    }

    // -- bolus cancel ---------------------------------------------------------------------------

    private fun cancelBolusBeepType(bolusBeepsEnabled: Boolean): String {
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(preferences.get(OmnipodBooleanPreferenceKey.BolusBeepsEnabled)).thenReturn(bolusBeepsEnabled)
        whenever(bleManager.connect()).thenReturn(Observable.empty())
        whenever(bleManager.sendCommand(any(), any())).thenReturn(Observable.empty())

        plugin.cancelBolus().blockingAwait()

        val sent = argumentCaptor<Command>()
        verify(bleManager).sendCommand(sent.capture(), any())
        return sent.firstValue.toString()
    }

    @Test
    fun `cancelBolus is silent when bolus beeps are switched off`() {
        // StopDeliveryCommand defaults to LONG_SINGLE_BEEP, so the pod beeped on every cancel.
        assertThat(cancelBolusBeepType(false)).contains("beepType=SILENT")
    }

    @Test
    fun `cancelBolus beeps when bolus beeps are switched on`() {
        assertThat(cancelBolusBeepType(true)).contains("beepType=LONG_SINGLE_BEEP")
    }

    // -- basal profile writes -----------------------------------------------------------------

    @Test
    fun `setNewBasalProfile before a pod is activated is deferred, not reported as written`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.NOT_STARTED)

        // The guard returns before the profile is read, so a bare mock is enough here
        // (core:objects, which holds the real profile types, is not on this test classpath).
        val result = runBlocking { plugin.setNewBasalProfile(mock<PumpProfile>()) }

        assertThat(result.success).isTrue()
        // enacted=true here would tell AAPS the pod is running this profile, and post
        // PROFILE_SET_OK, for a write that never left the phone.
        assertThat(result.enacted).isFalse()
        verify(bleManager, never()).sendCommand(any(), any())
    }

    // -- zero temporary basal while the pod is not delivering ---------------------------------
    // Mirrors what the Dash driver does in checkPodKaput()/createFakeTBRWhenNoActivePod(): tell
    // AAPS that no insulin is going in, so the basal program is not counted as delivered.

    private fun noRunningTempBasal() = PumpSync.PumpState(
        temporaryBasal = null, extendedBolus = null, bolus = null, profile = null, serialNumber = ""
    )

    private fun zeroTempBasalAlreadyRunning(
        type: PumpSync.TemporaryBasalType = PumpSync.TemporaryBasalType.PUMP_SUSPEND
    ) = PumpSync.PumpState(
        temporaryBasal = PumpSync.PumpState.TemporaryBasal(
            timestamp = System.currentTimeMillis(),
            duration = T.hours(80).msecs(),
            rate = 0.0,
            isAbsolute = true,
            type = type,
            id = 1L,
            pumpId = 1L,
            pumpType = PumpType.OMNIPOD_5,
            pumpSerial = "12345"
        ),
        extendedBolus = null, bolus = null, profile = null, serialNumber = ""
    )

    private fun stubStatusPoll(status: DeliveryStatus, reply: Boolean = true) {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.COMPLETED)
        whenever(podStateManager.podId).thenReturn(12345L)
        whenever(podStateManager.ltk).thenReturn(byteArrayOf(1))
        whenever(podStateManager.deliveryStatus).thenReturn(status)
        whenever(bleManager.connect()).thenReturn(Observable.empty())
        val response = mock<DefaultStatusResponse>()
        whenever(bleManager.sendCommand(argThat<Command> { this is GetStatusCommand }, eq(DefaultStatusResponse::class))).thenAnswer {
            if (reply) Observable.just<PodEvent>(PodEvent.ResponseReceived(it.getArgument<Command>(0), response))
            else Observable.empty<PodEvent>()
        }
    }

    @Test
    fun `a confirmed basal status ends a stale temporary basal`() = runBlocking<Unit> {
        stubStatusPoll(DeliveryStatus.BASAL_ACTIVE)
        whenever(pumpSync.expectedPumpState()).thenReturn(zeroTempBasalAlreadyRunning(PumpSync.TemporaryBasalType.NORMAL))

        plugin.getPumpStatus("test")

        verify(podStateManager).activeTempBasalStartTime = null
        verify(pumpSync).syncStopTemporaryBasalWithPumpId(any(), any(), eq(PumpType.OMNIPOD_5), eq("12345"), eq(false))
    }

    @Test
    fun `a confirmed basal status preserves a record while a dose is unresolved`() = runBlocking<Unit> {
        stubStatusPoll(DeliveryStatus.BASAL_ACTIVE)
        whenever(podStateManager.pendingDoseCommand).thenReturn(pendingBolus(sequenceNumber = 4))
        whenever(podStateManager.bolusPulsesRemaining).thenReturn(null)
        whenever(pumpSync.expectedPumpState()).thenReturn(zeroTempBasalAlreadyRunning())

        plugin.getPumpStatus("test")

        verify(podStateManager, never()).pendingDoseCommand = null
        verify(pumpSync, never()).syncStopTemporaryBasalWithPumpId(any(), any(), any(), any(), any())
    }

    @Test
    fun `a suspended pod preserves the suspension record`() = runBlocking<Unit> {
        stubStatusPoll(DeliveryStatus.SUSPENDED)
        whenever(pumpSync.expectedPumpState()).thenReturn(zeroTempBasalAlreadyRunning())

        plugin.getPumpStatus("test")

        verify(pumpSync, never()).syncStopTemporaryBasalWithPumpId(any(), any(), any(), any(), any())
        verify(pumpSync, never()).syncTemporaryBasalWithPumpId(any(), any(), any(), any(), any(), any(), any(), any())
    }

    @Test
    fun `a driver suspended pod preserves the record even when the reply reports basal`() = runBlocking<Unit> {
        stubStatusPoll(DeliveryStatus.BASAL_ACTIVE)
        whenever(podStateManager.deliverySuspended).thenReturn(true)
        whenever(pumpSync.expectedPumpState()).thenReturn(zeroTempBasalAlreadyRunning(PumpSync.TemporaryBasalType.NORMAL))

        plugin.getPumpStatus("test")

        verify(pumpSync, never()).syncStopTemporaryBasalWithPumpId(any(), any(), any(), any(), any())
    }

    @Test
    fun `an unanswered status read preserves the record despite cached basal status`() = runBlocking<Unit> {
        stubStatusPoll(DeliveryStatus.BASAL_ACTIVE, reply = false)
        whenever(pumpSync.expectedPumpState()).thenReturn(zeroTempBasalAlreadyRunning())

        plugin.getPumpStatus("test")

        verify(pumpSync, never()).syncStopTemporaryBasalWithPumpId(any(), any(), any(), any(), any())
    }

    @Test
    fun `syncStoppedDelivery records a zero temporary basal when no pod is activated`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.NOT_STARTED)

        runBlocking {
            whenever(pumpSync.expectedPumpState()).thenReturn(noRunningTempBasal())

            plugin.syncStoppedDelivery()

            verify(pumpSync).syncTemporaryBasalWithPumpId(
                any(), argThat { cU == 0.0 }, any(), eq(true),
                eq(PumpSync.TemporaryBasalType.PUMP_SUSPEND), any(), eq(PumpType.OMNIPOD_5), any()
            )
        }
    }

    @Test
    fun `syncStoppedDelivery records a zero temporary basal when the pod has faulted`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.COMPLETED)
        // isPodKaput is a default interface getter, so a mock bypasses the derivation from
        // podStatus - stub the result itself (same reason as in PersistedO5PodStateManagerTest).
        whenever(podStateManager.isPodKaput).thenReturn(true)

        runBlocking {
            whenever(pumpSync.expectedPumpState()).thenReturn(noRunningTempBasal())

            plugin.syncStoppedDelivery()

            verify(pumpSync).syncTemporaryBasalWithPumpId(
                any(), argThat { cU == 0.0 }, any(), eq(true),
                eq(PumpSync.TemporaryBasalType.PUMP_SUSPEND), any(), eq(PumpType.OMNIPOD_5), any()
            )
        }
    }

    @Test
    fun `a fault replaces the loop zero basal and repeated reads preserve the pump suspend record`() = runBlocking<Unit> {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.COMPLETED)
        whenever(podStateManager.isPodKaput).thenReturn(true)
        whenever(pumpSync.expectedPumpState()).thenReturn(
            zeroTempBasalAlreadyRunning(PumpSync.TemporaryBasalType.NORMAL),
            zeroTempBasalAlreadyRunning()
        )

        plugin.syncStoppedDelivery()
        plugin.syncStoppedDelivery()

        verify(pumpSync).syncTemporaryBasalWithPumpId(
            any(), argThat { cU == 0.0 }, any(), eq(true),
            eq(PumpSync.TemporaryBasalType.PUMP_SUSPEND), any(), eq(PumpType.OMNIPOD_5), any()
        )
        verify(pumpSync).syncTemporaryBasalWithPumpId(any(), any(), any(), any(), anyOrNull(), any(), any(), any())
    }

    @Test
    fun `syncStoppedDelivery leaves a running pod alone`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.COMPLETED)
        whenever(podStateManager.isPodKaput).thenReturn(false)

        runBlocking {
            whenever(pumpSync.expectedPumpState()).thenReturn(noRunningTempBasal())

            plugin.syncStoppedDelivery()

            verify(pumpSync, never()).syncTemporaryBasalWithPumpId(
                any(), any(), any(), any(), any(), any(), any(), any()
            )
        }
    }

    @Test
    fun `syncStoppedDelivery records a zero temporary basal while delivery is suspended`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.COMPLETED)
        whenever(podStateManager.isPodKaput).thenReturn(false)
        whenever(podStateManager.deliverySuspended).thenReturn(true)

        runBlocking {
            whenever(pumpSync.expectedPumpState()).thenReturn(noRunningTempBasal())

            plugin.syncStoppedDelivery()

            verify(pumpSync).syncTemporaryBasalWithPumpId(
                any(), argThat { cU == 0.0 }, any(), eq(true),
                eq(PumpSync.TemporaryBasalType.PUMP_SUSPEND), any(), eq(PumpType.OMNIPOD_5), any()
            )
        }
    }

    @Test
    fun `syncStoppedDelivery ends our own zero temporary basal once the pod delivers again`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.COMPLETED)
        whenever(podStateManager.isPodKaput).thenReturn(false)

        runBlocking {
            whenever(pumpSync.expectedPumpState()).thenReturn(zeroTempBasalAlreadyRunning())

            plugin.syncStoppedDelivery()

            verify(pumpSync).syncStopTemporaryBasalWithPumpId(
                any(), any(), eq(PumpType.OMNIPOD_5), any(), any()
            )
        }
    }

    @Test
    fun `syncStoppedDelivery leaves a zero temporary basal the loop asked for alone`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.COMPLETED)
        whenever(podStateManager.isPodKaput).thenReturn(false)

        runBlocking {
            whenever(pumpSync.expectedPumpState()).thenReturn(zeroTempBasalAlreadyRunning(PumpSync.TemporaryBasalType.NORMAL))

            plugin.syncStoppedDelivery()

            verify(pumpSync, never()).syncStopTemporaryBasalWithPumpId(
                any(), any(), any(), any(), any()
            )
        }
    }

    @Test
    fun `syncStoppedDelivery does not write again while a zero temporary basal is already running`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.NOT_STARTED)

        runBlocking {
            whenever(pumpSync.expectedPumpState()).thenReturn(zeroTempBasalAlreadyRunning())

            plugin.syncStoppedDelivery()

            verify(pumpSync, never()).syncTemporaryBasalWithPumpId(
                any(), any(), any(), any(), any(), any(), any(), any()
            )
        }
    }
}
