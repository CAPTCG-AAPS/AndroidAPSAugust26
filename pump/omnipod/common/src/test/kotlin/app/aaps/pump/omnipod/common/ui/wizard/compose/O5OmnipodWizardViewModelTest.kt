package app.aaps.pump.omnipod.common.ui.wizard.compose

import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.TE
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.insulin.InsulinManager
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileRepository
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.PumpProfile
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.omnipod.common.O5PumpPlugin
import app.aaps.pump.omnipod.common.R as CommonR
import app.aaps.pump.omnipod.common.bledriver.pod.response.SetUniqueIdResponse
import app.aaps.pump.omnipod.common.bledriver.pod.response.AlarmStatusResponse
import app.aaps.pump.omnipod.common.bledriver.pod.definition.PodStatus
import app.aaps.pump.omnipod.common.bledriver.pod.response.DefaultStatusResponse
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import app.aaps.pump.omnipod.common.bledriver.comm.O5BleManager
import app.aaps.pump.omnipod.common.bledriver.event.PodEvent
import app.aaps.pump.omnipod.common.bledriver.pod.command.GetVersionCommand
import app.aaps.pump.omnipod.common.bledriver.pod.definition.ActivationProgress
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlarmType
import app.aaps.pump.omnipod.common.bledriver.pod.response.VersionResponse
import app.aaps.pump.omnipod.common.bledriver.pod.state.InMemoryO5PodStateManager
import app.aaps.pump.omnipod.common.bledriver.pod.state.O5PodStateManager
import com.google.common.truth.Truth.assertThat
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.schedulers.Schedulers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever

/**
 * Mirrors [app.aaps.pump.omnipod.dash.ui.wizard.compose.DashOmnipodWizardViewModelTest]'s
 * pattern for O5's concrete [O5OmnipodWizardViewModel] - covers the synchronous,
 * pure wizard-navigation and selection logic inherited from
 * [OmnipodWizardViewModel] plus O5-specific behavior, including activation finalization
 * after cannula insertion has been confirmed.
 *
 * The VM's `init{}` launches a coroutine via `viewModelScope`. A `StandardTestDispatcher`
 * as Main defers that coroutine (no `advanceUntilIdle()` here), so construction stays
 * clean and every assertion runs against the deterministic default state.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class O5OmnipodWizardViewModelTest {

    @Mock private lateinit var bleManager: O5BleManager
    @Mock private lateinit var podStateManager: O5PodStateManager
    @Mock private lateinit var preferences: Preferences
    @Mock private lateinit var rh: ResourceHelper
    @Mock private lateinit var commandQueue: CommandQueue
    @Mock private lateinit var pump: O5PumpPlugin
    @Mock private lateinit var notificationManager: NotificationManager
    @Mock private lateinit var pumpSync: PumpSync
    @Mock private lateinit var insulinManager: InsulinManager
    @Mock private lateinit var profileFunction: ProfileFunction
    @Mock private lateinit var profileRepository: ProfileRepository
    @Mock private lateinit var persistenceLayer: PersistenceLayer
    @Mock private lateinit var pumpEnactResultProvider: () -> PumpEnactResult
    @Mock private lateinit var logger: AAPSLogger
    @Mock private lateinit var aapsSchedulers: AapsSchedulers

    private lateinit var sut: O5OmnipodWizardViewModel

    @BeforeEach
    fun setUp() {
        MockitoAnnotations.openMocks(this)
        Dispatchers.setMain(StandardTestDispatcher())
        sut = createViewModel(podStateManager)
    }

    private fun createViewModel(state: O5PodStateManager) =
        O5OmnipodWizardViewModel(
            bleManager, state, preferences, rh, commandQueue, pump,
            notificationManager, pumpSync, insulinManager, persistenceLayer,
            profileFunction, profileRepository, pumpEnactResultProvider, logger, aapsSchedulers, mock()
        )

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `discard uses the pump removal path`() {
        sut.discardPod()

        verify(pump).discardPod()
    }

    @Test
    fun defaultState_isIdleAndUninitialized() {
        assertThat(sut.currentStep.value).isNull()
        assertThat(sut.totalSteps.value).isEqualTo(0)
        assertThat(sut.currentStepIndex.value).isEqualTo(0)
        assertThat(sut.canGoBack.value).isFalse()
        assertThat(sut.actionState.value).isEqualTo(ActionState.Idle)
        assertThat(sut.ready.value).isFalse()
        assertThat(sut.availableInsulins.value).isEmpty()
        assertThat(sut.selectedInsulin.value).isNull()
        assertThat(sut.showInsulinStep).isFalse()
        assertThat(sut.siteLocation.value).isEqualTo(TE.Location.NONE)
        assertThat(sut.siteArrow.value).isEqualTo(TE.Arrow.NONE)
    }

    @Test
    fun `activation clears stale temp basal state after cannula insertion`() {
        val state = InMemoryO5PodStateManager().apply {
            podId = 12345L
            activationProgress = ActivationProgress.CANNULA_INSERTED
            activeTempBasalStartTime = 1_000L
            activeTempBasalRate = 0.0
            activeTempBasalDurationMinutes = 4_800
        }
        val profile = mock<PumpProfile>()
        whenever(profile.getBasalValues()).thenReturn(arrayOf(Profile.ProfileValue(0, 1.0)))
        runBlocking {
            whenever(pumpSync.expectedPumpState()).thenReturn(PumpSync.PumpState(null, null, null, profile, "12345"))
        }
        val success = mock<PumpEnactResult>()
        whenever(pumpEnactResultProvider()).thenReturn(success)
        whenever(success.success(true)).thenReturn(success)
        whenever(success.success).thenReturn(true)
        whenever(aapsSchedulers.io).thenReturn(Schedulers.trampoline())
        whenever(aapsSchedulers.main).thenReturn(Schedulers.trampoline())

        val wizard = createViewModel(state)
        wizard.moveToStep(OmnipodWizardStep.INSERT_CANNULA)
        wizard.executeAction()
        val result = runBlocking {
            withTimeout(5_000) { wizard.actionState.first { it is ActionState.Success || it is ActionState.Error } }
        }

        assertThat(result).isEqualTo(ActionState.Success(success))
        assertThat(state.activationProgress).isEqualTo(ActivationProgress.COMPLETED)
        assertThat(state.activeTempBasalStartTime).isNull()
        assertThat(state.activeTempBasalRate).isNull()
        assertThat(state.activeTempBasalDurationMinutes).isNull()
        verifyNoInteractions(bleManager)
    }

    @Test
    fun `failed first activation command can retry pairing`() {
        val state = InMemoryO5PodStateManager()
        val wizard = createViewModel(state)
        val firstKey = byteArrayOf(1)
        val retryKey = byteArrayOf(2)
        val versionFailure = "Version reply lost"
        val aidFailure = "AID setup interrupted"
        whenever(bleManager.pairNewPod()).thenReturn(
            Observable.defer {
                assertThat(state.ltk).isNull()
                state.ltk = firstKey
                Observable.empty<PodEvent>()
            },
            Observable.defer {
                assertThat(state.ltk).isNull()
                state.ltk = retryKey
                Observable.empty<PodEvent>()
            }
        )
        whenever(bleManager.sendCommand(any<GetVersionCommand>(), eq(VersionResponse::class)))
            .thenReturn(Observable.error(IllegalStateException(versionFailure)))
            .thenAnswer { invocation ->
                Observable.just(PodEvent.ResponseReceived(invocation.getArgument<GetVersionCommand>(0), mock<VersionResponse>()))
            }
        whenever(bleManager.sendAidSetupCommands()).thenReturn(Completable.error(IllegalStateException(aidFailure)))

        assertThat(runInitialization(wizard, versionFailure)).isEqualTo(ActionState.Error(versionFailure))
        assertThat(state.activationProgress).isEqualTo(ActivationProgress.NOT_STARTED)
        assertThat(state.ltk).isSameInstanceAs(firstKey)
        assertThat(wizard.shouldOfferDeactivationAfterActivationFailure()).isFalse()

        assertThat(runInitialization(wizard, aidFailure)).isEqualTo(ActionState.Error(aidFailure))
        assertThat(state.activationProgress).isEqualTo(ActivationProgress.GOT_POD_VERSION)
        assertThat(state.ltk).isSameInstanceAs(retryKey)
        inOrder(bleManager) {
            verify(bleManager).pairNewPod()
            verify(bleManager).sendCommand(any<GetVersionCommand>(), eq(VersionResponse::class))
            verify(bleManager).disconnect(closeGatt = true)
            verify(bleManager).pairNewPod()
            verify(bleManager).sendCommand(any<GetVersionCommand>(), eq(VersionResponse::class))
            verify(bleManager).sendAidSetupCommands()
        }
    }

    @Test
    fun `retry preserves activation that already received the pod version`() {
        val originalKey = byteArrayOf(1)
        val aidFailure = "AID setup interrupted"
        val state = InMemoryO5PodStateManager().apply {
            ltk = originalKey
            podId = 12345L
            activationProgress = ActivationProgress.GOT_POD_VERSION
        }
        whenever(bleManager.sendAidSetupCommands()).thenReturn(Completable.error(IllegalStateException(aidFailure)))

        assertThat(runInitialization(createViewModel(state), aidFailure)).isEqualTo(ActionState.Error(aidFailure))

        assertThat(state.activationProgress).isEqualTo(ActivationProgress.GOT_POD_VERSION)
        assertThat(state.ltk).isSameInstanceAs(originalKey)
        assertThat(state.podId).isEqualTo(12345L)
        verify(bleManager).sendAidSetupCommands()
        verifyNoMoreInteractions(bleManager)
    }

    @ParameterizedTest
    @EnumSource(value = OmnipodWizardStep::class, names = ["INITIALIZE_POD", "INSERT_CANNULA"])
    fun `activation fault shows its code and offers deactivation`(step: OmnipodWizardStep) {
        val state = InMemoryO5PodStateManager().apply {
            controllerId = 123L
            podId = 12345L
            ltk = byteArrayOf(1)
            activationProgress = if (step == OmnipodWizardStep.INITIALIZE_POD) ActivationProgress.AID_SETUP else ActivationProgress.PHASE_1_COMPLETED

        }
        val version = mock<VersionResponse>()
        whenever(version.lotNumber).thenReturn(1L)
        whenever(version.podSequenceNumber).thenReturn(1L)
        state.updateFromVersionResponse(version)
        val alarm = mock<AlarmStatusResponse>()
        whenever(alarm.alarmType).thenReturn(AlarmType.ALARM_OCCLUDED)
        whenever(alarm.podStatus).thenReturn(PodStatus.ALARM)
        val profile = mock<PumpProfile>()
        whenever(profile.getBasalValues()).thenReturn(arrayOf(Profile.ProfileValue(0, 1.0)))
        runBlocking {
            whenever(pumpSync.expectedPumpState()).thenReturn(PumpSync.PumpState(null, null, null, profile, "12345"))
        }
        whenever(bleManager.sendCommand(any(), eq(if (step == OmnipodWizardStep.INITIALIZE_POD) SetUniqueIdResponse::class else DefaultStatusResponse::class)))
            .thenAnswer {
                state.updateFromAlarmStatusResponse(alarm)
                Observable.error<PodEvent>(IllegalStateException("Technical activation failure"))
            }
        val message = "Pod Fault: 020 ALARM_OCCLUDED"
        whenever(rh.gs(CommonR.string.omnipod_common_pod_status_pod_fault_description, 20, "ALARM_OCCLUDED")).thenReturn(message)
        val wizard = createViewModel(state)

        assertThat(runInitialization(wizard, message, step)).isEqualTo(ActionState.Error(message))
        assertThat(wizard.shouldOfferDeactivationAfterActivationFailure()).isTrue()
        wizard.startDeactivationAfterActivationFailure { error("Wizard closed after activation failure") }
        assertThat(wizard.currentStep.value).isEqualTo(OmnipodWizardStep.START_POD_DEACTIVATION)
        assertThat(wizard.actionState.value).isEqualTo(ActionState.Idle)
    }

    private fun runInitialization(
        wizard: O5OmnipodWizardViewModel,
        expectedError: String,
        step: OmnipodWizardStep = OmnipodWizardStep.INITIALIZE_POD
    ): ActionState {
        val failure = mock<PumpEnactResult>()
        whenever(pumpEnactResultProvider()).thenReturn(failure)
        whenever(failure.success(false)).thenReturn(failure)
        whenever(failure.comment(expectedError)).thenReturn(failure)
        whenever(failure.comment).thenReturn(expectedError)
        whenever(aapsSchedulers.io).thenReturn(Schedulers.trampoline())
        whenever(aapsSchedulers.main).thenReturn(Schedulers.trampoline())
        wizard.moveToStep(step)
        wizard.executeAction()
        val result = runBlocking {
            withTimeout(5_000) { wizard.actionState.first { it is ActionState.Error || it is ActionState.Success } }
        }
        verify(failure).comment(expectedError)
        return result
    }

    @Test
    fun pumpSource_isOmnipod5() {
        assertThat(sut.pumpSource).isEqualTo(Sources.Omnipod5)
    }

    @Test
    fun isPodInAlarm_reflectsAlarmType_unlikeDashsUnimplementedStub() {
        whenever(podStateManager.alarmType).thenReturn(null)
        assertThat(sut.isPodInAlarm()).isFalse()

        whenever(podStateManager.alarmType).thenReturn(AlarmType.ALARM_EMPTY_RESERVOIR)
        assertThat(sut.isPodInAlarm()).isTrue()
    }

    @Test
    fun podStateQueries_reflectActivationTimeoutAndPairingState() {
        whenever(podStateManager.isPodActivationTimeExceeded).thenReturn(true)
        whenever(podStateManager.ltk).thenReturn(null)

        assertThat(sut.isPodActivationTimeExceeded()).isTrue()
        // Nothing to deactivate until the pod is actually paired.
        assertThat(sut.isPodDeactivatable()).isFalse()

        whenever(podStateManager.ltk).thenReturn(ByteArray(16))
        whenever(podStateManager.controllerId).thenReturn(0x11223340L)
        whenever(podStateManager.podId).thenReturn(0x11223341L)

        assertThat(sut.isPodDeactivatable()).isTrue()
    }

    @Test
    fun podStateQueries_doNotReportActivationTimeoutForOtherStates() {
        whenever(podStateManager.isPodActivationTimeExceeded).thenReturn(false)

        assertThat(sut.isPodActivationTimeExceeded()).isFalse()
    }

    @Test
    fun `ALARM without a fault code offers Deactivate Pod`() {
        whenever(podStateManager.ltk).thenReturn(byteArrayOf(1))
        whenever(podStateManager.controllerId).thenReturn(123L)
        whenever(podStateManager.podId).thenReturn(456L)
        whenever(podStateManager.alarmType).thenReturn(AlarmType.NONE)
        whenever(podStateManager.podStatus).thenReturn(PodStatus.CLUTCH_DRIVE_ENGAGED)

        assertThat(sut.shouldOfferDeactivationAfterActivationFailure()).isFalse()

        whenever(podStateManager.podStatus).thenReturn(PodStatus.ALARM)
        whenever(podStateManager.alarmType).thenReturn(null)

        assertThat(sut.shouldOfferDeactivationAfterActivationFailure()).isTrue()
    }

    @Test
    fun profileGateStep_hasNoBodyTextResource() {
        // PROFILE_GATE uses its own composable and returns the literal 0 (deterministic, no R lookup).
        assertThat(sut.getTextForStep(OmnipodWizardStep.PROFILE_GATE)).isEqualTo(0)
    }

    @Test
    fun everyWizardStep_hasATitleAndTextResourceMapping() {
        // getTitleForStep/getTextForStep are non-exhaustive `when` blocks over an enum with
        // no `else` branch - a missing case would be a compile error, but this locks down
        // that every step really does resolve to *some* non-crashing resource id at runtime too.
        for (step in OmnipodWizardStep.entries) {
            sut.getTitleForStep(step) // must not throw
            sut.getTextForStep(step) // must not throw
        }
    }

    @Test
    fun initializeDeactivation_buildsThreeStepFlow() {
        sut.initializeDeactivation()

        assertThat(sut.totalSteps.value).isEqualTo(3)
        assertThat(sut.currentStepIndex.value).isEqualTo(0)
        assertThat(sut.currentStep.value).isEqualTo(OmnipodWizardStep.START_POD_DEACTIVATION)
        assertThat(sut.canGoBack.value).isFalse()

        sut.moveToNext()
        assertThat(sut.currentStepIndex.value).isEqualTo(1)
        assertThat(sut.currentStep.value).isEqualTo(OmnipodWizardStep.DEACTIVATE_POD)

        sut.moveToNext()
        assertThat(sut.currentStepIndex.value).isEqualTo(2)
        assertThat(sut.currentStep.value).isEqualTo(OmnipodWizardStep.POD_DEACTIVATED)
    }

    @Test
    fun initializeActivationLong_buildsFullFlow_withoutOptionalSteps() {
        // No extra profile gate, no insulin step (0 insulins), no site-location step.
        whenever(preferences.get(BooleanKey.SiteRotationManagePump)).thenReturn(false)

        sut.initializeActivation(ActivationType.LONG)

        assertThat(sut.totalSteps.value).isEqualTo(5)
        assertThat(sut.currentStepIndex.value).isEqualTo(0)
        assertThat(sut.currentStep.value).isEqualTo(OmnipodWizardStep.START_POD_ACTIVATION)

        sut.moveToNext()
        assertThat(sut.currentStep.value).isEqualTo(OmnipodWizardStep.INITIALIZE_POD)
    }

    @Test
    fun selectInsulin_updatesSelectedInsulin() {
        val insulin: ICfg = mock()

        sut.selectInsulin(insulin)

        assertThat(sut.selectedInsulin.value).isSameInstanceAs(insulin)
    }

    @Test
    fun selectProfile_updatesSelectedProfile() {
        sut.selectProfile("Default")

        assertThat(sut.selectedProfile.value).isEqualTo("Default")
    }

    @Test
    fun updateSiteLocationAndArrow_areReflectedInSelectors() {
        sut.updateSiteLocation(TE.Location.SIDE_RIGHT_UPPER_ARM)
        sut.updateSiteArrow(TE.Arrow.UP)

        assertThat(sut.siteLocation.value).isEqualTo(TE.Location.SIDE_RIGHT_UPPER_ARM)
        assertThat(sut.siteArrow.value).isEqualTo(TE.Arrow.UP)
        assertThat(sut.getSelectedSiteLocation()).isEqualTo(TE.Location.SIDE_RIGHT_UPPER_ARM)
        assertThat(sut.getSelectedSiteArrow()).isEqualTo(TE.Arrow.UP)
    }
}
