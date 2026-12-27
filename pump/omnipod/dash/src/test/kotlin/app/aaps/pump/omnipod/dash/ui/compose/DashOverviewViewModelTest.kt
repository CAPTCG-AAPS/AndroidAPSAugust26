package app.aaps.pump.omnipod.dash.ui.compose

import app.aaps.core.interfaces.pump.PumpRate
import android.content.Context
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.pump.omnipod.common.ui.wizard.compose.ActivationType
import app.aaps.pump.omnipod.common.ui.wizard.compose.OmnipodOverviewEvent
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventPumpStatusChanged
import app.aaps.core.interfaces.rx.events.EventQueueChanged
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.compose.StatusLevel
import app.aaps.core.ui.compose.pump.PumpInfoRow
import app.aaps.pump.omnipod.common.EventOmnipodDashPumpValuesChanged
import app.aaps.pump.omnipod.common.bledriver.pod.definition.ActivationProgress
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlarmType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.PodStatus
import app.aaps.pump.omnipod.common.bledriver.pod.state.OmnipodDashPodStateManager
import app.aaps.pump.omnipod.common.bledriver.pod.state.OmnipodDashPodStateManagerImpl
import app.aaps.pump.omnipod.common.keys.DashStringNonPreferenceKey
import app.aaps.pump.omnipod.dash.OmnipodDashPumpPlugin
import app.aaps.pump.omnipod.dash.R
import app.aaps.pump.omnipod.dash.driver.OmnipodDashManager
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.any
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.anyVararg
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.isA
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import app.aaps.core.ui.R as CoreUiR
import app.aaps.pump.omnipod.common.R as CommonR

/**
 * Unit test for [DashOverviewViewModel]'s [PumpOverviewUiState] assembly (the initial value produced
 * by buildUiState()). The screen rendering itself is covered by core:ui's PumpOverviewScreenTest.
 *
 * Most tests keep the pod in the pre-activation ("not initialized", activationProgress = NOT_STARTED)
 * state which is the least stub-heavy branch of buildInfoRows(): it emits placeholder rows and never
 * dereferences the pod's optional fields (basalProgram, lastBolus, time, expiry, ...) nor the pump
 * plugin's model()/determineCorrect* helpers.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class DashOverviewViewModelTest {

    @Mock private lateinit var rh: ResourceHelper
    @Mock private lateinit var podStateManager: OmnipodDashPodStateManager
    @Mock private lateinit var omnipodManager: OmnipodDashManager
    @Mock private lateinit var commandQueue: CommandQueue
    @Mock private lateinit var rxBus: RxBus
    @Mock private lateinit var dateUtil: DateUtil
    @Mock private lateinit var preferences: Preferences
    @Mock private lateinit var profileFunction: ProfileFunction
    @Mock private lateinit var notificationManager: NotificationManager
    @Mock private lateinit var uiInteraction: UiInteraction
    @Mock private lateinit var config: Config
    @Mock private lateinit var aapsLogger: AAPSLogger
    @Mock private lateinit var ch: ConcentrationHelper
    @Mock private lateinit var context: Context

    private val omnipodDashPumpPlugin: OmnipodDashPumpPlugin = mock()

    @BeforeEach
    fun setUp() {
        MockitoAnnotations.openMocks(this)
        Dispatchers.setMain(UnconfinedTestDispatcher())

        // rx wiring touched at construction: PumpCommunicationStatus subscribes to these two, and the
        // omnipodRefresh field launches a collector on EventOmnipodDashPumpValuesChanged.
        whenever(rxBus.toFlow(EventPumpStatusChanged::class)).thenReturn(emptyFlow())
        whenever(rxBus.toFlow(EventQueueChanged::class)).thenReturn(emptyFlow())
        whenever(rxBus.toFlow(EventOmnipodDashPumpValuesChanged::class)).thenReturn(emptyFlow())

        // buildUiState() reads activationProgress heavily; NOT_STARTED keeps the simple pre-activation branch.
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.NOT_STARTED)

        // Every info-row / action label goes through rh.gs(Int); unstubbed returns null -> non-null String NPE.
        whenever(rh.gs(any<Int>())).thenReturn("label")
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel() = DashOverviewViewModel(
        rh, podStateManager, omnipodManager, omnipodDashPumpPlugin, commandQueue, rxBus, dateUtil,
        preferences, profileFunction, notificationManager, uiInteraction, config,
        aapsLogger, ch, context
    )

    @Test
    fun `an activated saved pod with no status still opens the overview`() {
        val savedPod = """{"activationProgress":"COMPLETED","uniqueId":123}"""
        whenever(preferences.getIfExists(DashStringNonPreferenceKey.PodState)).thenReturn(savedPod)
        whenever(preferences.get(DashStringNonPreferenceKey.PodState)).thenReturn(savedPod)
        podStateManager = OmnipodDashPodStateManagerImpl(aapsLogger, rxBus, preferences)
        whenever(rh.gs(any<Int>(), anyVararg<Any>())).thenReturn("value")
        whenever(rh.gs(CommonR.string.omnipod_common_overview_pod_status)).thenReturn("Pod status")

        val rows = createViewModel().uiState.value.infoRows.filterIsInstance<PumpInfoRow>()

        assertThat(rows.single { it.label == "Pod status" }.value).isEqualTo("-")
    }

    @Test
    fun `a saved basal program from Main-Add-Pump05 opens with its original basal rate`() {
        val savedPod = """{"activationProgress":"COMPLETED","podStatus":"RUNNING_ABOVE_MIN_VOLUME","uniqueId":123,
            "basalProgram":{"mutableSegmentsOrNull":[{"startSlotIndex":0,"endSlotIndex":48,"basalRateInHundredthUnitsPerHour":125}]}}"""
        whenever(preferences.getIfExists(DashStringNonPreferenceKey.PodState)).thenReturn(savedPod)
        whenever(preferences.get(DashStringNonPreferenceKey.PodState)).thenReturn(savedPod)
        podStateManager = OmnipodDashPodStateManagerImpl(aapsLogger, rxBus, preferences)
        whenever(rh.gs(any<Int>(), anyVararg<Any>())).thenReturn("value")
        whenever(omnipodDashPumpPlugin.model()).thenReturn(PumpType.OMNIPOD_DASH)
        whenever(rh.gs(CommonR.string.omnipod_common_overview_base_basal_rate)).thenReturn("Base basal rate")
        whenever(ch.basalRateString(PumpRate(1.25), isAbsolute = true)).thenReturn("1.25 U/h")

        val rows = createViewModel().uiState.value.infoRows.filterIsInstance<PumpInfoRow>()

        assertThat(rows.single { it.label == "Base basal rate" }.value).isEqualTo("1.25 U/h")
        assertThat(podStateManager.basalProgram?.hourlyRates()).isEqualTo(List(24) { 1.25 })
    }

    @Test
    fun `an activated pod without saved basal segments displays an unavailable rate`() {
        val savedPod = """{"activationProgress":"COMPLETED","podStatus":"RUNNING_ABOVE_MIN_VOLUME",
            "uniqueId":123,"basalProgram":{}}"""
        whenever(preferences.getIfExists(DashStringNonPreferenceKey.PodState)).thenReturn(savedPod)
        whenever(preferences.get(DashStringNonPreferenceKey.PodState)).thenReturn(savedPod)
        podStateManager = OmnipodDashPodStateManagerImpl(aapsLogger, rxBus, preferences)
        whenever(rh.gs(any<Int>(), anyVararg<Any>())).thenReturn("value")
        whenever(rh.gs(CommonR.string.omnipod_common_overview_base_basal_rate)).thenReturn("Base basal rate")

        val rows = createViewModel().uiState.value.infoRows.filterIsInstance<PumpInfoRow>()

        assertThat(rows.single { it.label == "Base basal rate" }.value).isEqualTo("-")
    }

    @Test
    fun `discard removes the Bluetooth bond before clearing pod state`() {
        createViewModel().confirmDiscardPod()

        inOrder(omnipodManager, podStateManager) {
            verify(omnipodManager).removeBond()
            verify(podStateManager).reset()
        }
    }

    @Test
    fun `discard clears the old reservoir and last bolus without a status read`() = runBlocking<Unit> {
        val savedPod =
            """{"activationProgress":"COMPLETED","podStatus":"RUNNING_ABOVE_MIN_VOLUME","uniqueId":123,
                "pulsesRemaining":400,"lastBolus":{"startTime":12345,"requestedUnits":1.0,
                "bolusUnitsRemaining":0.0,"deliveryComplete":true,"historyId":1,"bolusType":"DEFAULT"}}"""
        whenever(preferences.getIfExists(DashStringNonPreferenceKey.PodState)).thenReturn(savedPod)
        whenever(preferences.get(DashStringNonPreferenceKey.PodState)).thenReturn(savedPod)
        podStateManager = OmnipodDashPodStateManagerImpl(aapsLogger, rxBus, preferences)
        val updates = MutableSharedFlow<EventOmnipodDashPumpValuesChanged>(replay = 1)
        whenever(rxBus.toFlow(EventOmnipodDashPumpValuesChanged::class)).thenReturn(updates)
        doAnswer { updates.tryEmit(it.getArgument(0)); Unit }.whenever(rxBus).send(isA<EventOmnipodDashPumpValuesChanged>())

        whenever(omnipodDashPumpPlugin.model()).thenReturn(PumpType.OMNIPOD_DASH)
        whenever(rh.gs(any<Int>(), anyVararg<Any>())).thenReturn("value")
        whenever(rh.gs(CoreUiR.string.reservoir_label)).thenReturn("Reservoir")
        whenever(rh.gs(CoreUiR.string.last_bolus_label)).thenReturn("Last bolus")
        whenever(rh.gs(CommonR.string.omnipod_common_overview_last_bolus)).thenReturn("Last bolus")
        whenever(ch.insulinAmountString(any())).thenReturn("20 U")
        whenever(ch.insulinAmountAgoString(any(), any())).thenReturn("1 U earlier")

        val overview = createViewModel()
        val before = overview.uiState.value.infoRows.filterIsInstance<PumpInfoRow>()
        assertThat(before.single { it.label == "Reservoir" }.value).isEqualTo("20 U")
        assertThat(before.single { it.label == "Last bolus" }.value).isEqualTo("1 U earlier")
        val refreshed = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(2_000) {
                overview.uiState.first { state ->
                    state.infoRows.filterIsInstance<PumpInfoRow>().any { it.label == "Reservoir" && it.value == "-" }
                }
            }
        }

        overview.confirmDiscardPod()

        val after = refreshed.await().infoRows.filterIsInstance<PumpInfoRow>()
        assertThat(after.single { it.label == "Reservoir" }.value).isEqualTo("-")
        assertThat(after.single { it.label == "Last bolus" }.value).isEqualTo("-")
        verify(rxBus).send(isA<EventOmnipodDashPumpValuesChanged>())
        verify(commandQueue, never()).readStatus(any())
    }

    @Test
    fun preActivation_buildsPlaceholderRows_criticalPodStatus_andOffersActivate() {
        whenever(rh.gs(CommonR.string.omnipod_common_overview_pod_status)).thenReturn("Pod status")
        whenever(rh.gs(CommonR.string.omnipod_common_pod_management_button_activate_pod)).thenReturn("Activate pod")
        whenever(rh.gs(CoreUiR.string.refresh)).thenReturn("Refresh")

        val state = createViewModel().uiState.value

        // Dash always renders the info section (unlike the Dana not-configured empty state).
        assertThat(state.infoRows).isNotEmpty()
        assertThat(state.statusBanner).isNull()
        assertThat(state.queueStatus).isNull()

        // Pre-activation pod is not activation-completed -> pod status row is CRITICAL.
        val podStatusRow = state.infoRows.filterIsInstance<PumpInfoRow>().first { it.label == "Pod status" }
        assertThat(podStatusRow.level).isEqualTo(StatusLevel.CRITICAL)

        // Refresh needs a set unique id (false here) -> disabled; management offers "Activate pod".
        val refresh = state.primaryActions.first { it.label == "Refresh" }
        assertThat(refresh.enabled).isFalse()
        val activate = state.managementActions.first { it.label == "Activate pod" }
        assertThat(activate.visible).isTrue()
    }

    /**
     * A pod that faults part way through activation (after it got its unique id) can only be removed with
     * "Deactivate": when deactivation fails, the wizard offers "Discard". "Discard" itself is not shown at
     * this point, so without "Deactivate" the pod could not be removed at all (#1217).
     */
    @Test
    fun pairedPodPartWayThroughActivation_offersDeactivate() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.PRIME_COMPLETED)
        whenever(podStateManager.isUniqueIdSet).thenReturn(true)
        whenever(podStateManager.uniqueId).thenReturn(123L)
        whenever(podStateManager.bluetoothAddress).thenReturn("00:11:22:33:44:55")
        // From SET_UNIQUE_ID on, the info rows also format values (firmware, durations, reservoir).
        whenever(rh.gs(any<Int>(), anyVararg<Any>())).thenReturn("value")
        whenever(ch.insulinAmountString(any())).thenReturn("50 U")
        whenever(rh.gs(CommonR.string.omnipod_common_pod_management_button_deactivate_pod)).thenReturn("Deactivate pod")

        val state = createViewModel().uiState.value

        val deactivate = state.managementActions.first { it.label == "Deactivate pod" }
        assertThat(deactivate.visible).isTrue()
        assertThat(deactivate.enabled).isTrue()
    }

    @Test
    fun patchChangeDeactivatesTheCurrentPodThenStartsNewActivation() {
        val viewModel = createViewModel()
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.COMPLETED)
        whenever(podStateManager.isActivationCompleted).thenReturn(true)

        assertThat(viewModel.patchChangeEvent()).isEqualTo(OmnipodOverviewEvent.StartDeactivation)

        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.NOT_STARTED)
        whenever(podStateManager.isActivationCompleted).thenReturn(false)
        assertThat(viewModel.patchChangeEvent()).isEqualTo(OmnipodOverviewEvent.StartActivation(ActivationType.LONG))
    }

    @Test
    fun patchChangeResumesAPartiallyActivatedPod() {
        val viewModel = createViewModel()
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.PRIME_COMPLETED)

        assertThat(viewModel.patchChangeEvent()).isEqualTo(OmnipodOverviewEvent.StartActivation(ActivationType.SHORT))
    }

    @ParameterizedTest
    @EnumSource(value = PodStatus::class, names = ["ALARM", "LUMP_OF_COAL"])
    fun failedActivation_offersDeactivateInsteadOfActivate(status: PodStatus) {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.PRIME_COMPLETED)
        whenever(podStateManager.podStatus).thenReturn(status)
        whenever(podStateManager.bluetoothAddress).thenReturn("00:11:22:33:44:55")
        whenever(podStateManager.isUniqueIdSet).thenReturn(true)
        whenever(podStateManager.uniqueId).thenReturn(123L)
        whenever(rh.gs(any<Int>(), anyVararg<Any>())).thenReturn("value")
        whenever(ch.insulinAmountString(any())).thenReturn("50 U")
        whenever(rh.gs(CommonR.string.omnipod_common_pod_management_button_activate_pod)).thenReturn("Activate pod")
        whenever(rh.gs(CommonR.string.omnipod_common_pod_management_button_deactivate_pod)).thenReturn("Deactivate pod")

        whenever(podStateManager.alarmType).thenReturn(if (status == PodStatus.LUMP_OF_COAL) AlarmType.NONE else null)
        whenever(rh.gs(CoreUiR.string.errors)).thenReturn("Errors")
        whenever(rh.gs(CommonR.string.omnipod_common_error_pod_fault_activation_time_exceeded)).thenReturn("Activation time exceeded")
        whenever(rh.gs(CommonR.string.omnipod_common_pod_status_pod_fault)).thenReturn("Pod Fault")

        val state = createViewModel().uiState.value
        val error = state.infoRows.filterIsInstance<PumpInfoRow>().first { it.label == "Errors" }
        assertThat(error.value).isEqualTo(if (status == PodStatus.LUMP_OF_COAL) "Activation time exceeded" else "Pod Fault")
        val actions = state.managementActions

        assertThat(actions.first { it.label == "Activate pod" }.visible).isFalse()
        val deactivate = actions.first { it.label == "Deactivate pod" }
        assertThat(deactivate.visible).isTrue()
        assertThat(deactivate.enabled).isTrue()
    }

    @Test
    fun noPairedPod_hidesDeactivate() {
        whenever(rh.gs(CommonR.string.omnipod_common_pod_management_button_deactivate_pod)).thenReturn("Deactivate pod")

        val state = createViewModel().uiState.value

        val deactivate = state.managementActions.first { it.label == "Deactivate pod" }
        assertThat(deactivate.visible).isFalse()
    }

    @Test
    fun poorConnectionQuality_marksBluetoothRowCritical() {
        // 50% success over >50 attempts -> connPct(50) < 70 && attempts > 50 -> CRITICAL.
        whenever(podStateManager.connectionSuccessRatio()).thenReturn(0.5f)
        whenever(podStateManager.successfulConnectionAttemptsAfterRetries).thenReturn(60)
        whenever(rh.gs(R.string.omnipod_dash_overview_bluetooth_connection_quality)).thenReturn("BT quality")

        val state = createViewModel().uiState.value

        val btQualityRow = state.infoRows.filterIsInstance<PumpInfoRow>().first { it.label == "BT quality" }
        assertThat(btQualityRow.level).isEqualTo(StatusLevel.CRITICAL)
    }
}
