package app.aaps.pump.omnipod.dash

import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.pump.BolusProgressData
import app.aaps.core.interfaces.pump.DetailedBolusInfo
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.PumpProfile
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.omnipod.common.bledriver.event.PodEvent
import app.aaps.pump.omnipod.common.bledriver.pod.command.GetStatusCommand
import app.aaps.pump.omnipod.common.bledriver.pod.definition.ActivationProgress
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlertType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.BolusType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.DeliveryStatus
import app.aaps.pump.omnipod.common.bledriver.pod.definition.PodConstants
import app.aaps.pump.omnipod.common.bledriver.pod.definition.PodStatus
import app.aaps.pump.omnipod.common.bledriver.pod.response.DefaultStatusResponse
import app.aaps.pump.omnipod.common.bledriver.pod.response.ResponseType
import app.aaps.pump.omnipod.common.bledriver.pod.state.CommandConfirmed
import app.aaps.pump.omnipod.common.bledriver.pod.state.OmnipodDashPodStateManager
import app.aaps.pump.omnipod.common.bledriver.pod.state.OmnipodDashPodStateManagerImpl
import app.aaps.pump.omnipod.common.definition.OmnipodCommandType
import app.aaps.pump.omnipod.common.history.data.BolusRecord
import app.aaps.pump.omnipod.common.history.data.HistoryRecord
import app.aaps.pump.omnipod.common.history.data.InitialResult
import app.aaps.pump.omnipod.common.keys.DashStringNonPreferenceKey
import app.aaps.pump.omnipod.common.queue.command.CommandDeliverBasalCorrection
import app.aaps.pump.omnipod.common.queue.command.CommandPlayTestBeep
import app.aaps.pump.omnipod.common.queue.command.CommandResumeDelivery
import app.aaps.pump.omnipod.common.queue.command.CommandSilenceAlerts
import app.aaps.pump.omnipod.common.queue.command.CommandUpdateAlertConfiguration
import app.aaps.pump.omnipod.dash.driver.OmnipodDashManager
import app.aaps.pump.omnipod.dash.history.DashHistory
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.gson.Gson
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Maybe
import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.core.Single
import java.time.ZonedDateTime
import java.util.EnumSet
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

class OmnipodDashProgrammingCommandTest : TestBaseWithProfile() {

    private val state = mock<OmnipodDashPodStateManager>()
    private val manager = mock<OmnipodDashManager>()
    private val history = mock<DashHistory>()
    private val queue = mock<CommandQueue>()
    private val sync = mock<PumpSync>()
    private val bolusProgressData = mock<BolusProgressData>()
    private lateinit var plugin: OmnipodDashPumpPlugin
    private var active: OmnipodDashPodStateManager.ActiveCommand? = null
    private var podAnswers = true
    private var podTakesCommand = true
    private val records = mutableMapOf<Long, HistoryRecord>()
    private var nextNumber: Short = 0

    private fun podAnswer(): Observable<PodEvent> = Observable.empty()

    @BeforeEach
    fun setup() = runBlocking<Unit> {
        plugin = OmnipodDashPumpPlugin(
            aapsLogger, rh, preferences, queue, manager, state, history, sync, rxBus,
            aapsSchedulers, mock(), notificationManager, pumpEnactResultProvider, bolusProgressData, mock(), mock(), mock()
        )
        val profile = mock<PumpProfile>()
        whenever(profile.getBasalValues()).thenReturn(arrayOf(Profile.ProfileValue(0, 1.0)))
        whenever(sync.expectedPumpState()).thenReturn(PumpSync.PumpState(null, null, null, profile, "12345"))
        // Shown while the end of a bolus is read
        whenever(rh.gs(R.string.checking_delivery_status)).thenReturn("checking")
        whenever(state.isPodRunning).thenReturn(true)
        whenever(state.isActivationCompleted).thenReturn(true)
        whenever(state.activationProgress).thenReturn(ActivationProgress.COMPLETED)
        whenever(state.deliveryStatus).thenReturn(DeliveryStatus.BASAL_ACTIVE)
        whenever(state.pulsesRemaining).thenReturn(null)
        // A mock would give 0 for both numbers, and they would clash before every command.
        whenever(state.sequenceNumberOfLastProgrammingCommand).thenReturn(null)
        whenever(state.messageSequenceNumber).thenAnswer { nextNumber }
        whenever(manager.getStatus(any())).thenAnswer {
            Observable.defer<PodEvent> {
                nextNumber = (nextNumber + 2).toShort()
                Observable.empty()
            }
        }
        whenever(state.activeCommand).thenAnswer { active }
        whenever(state.observeNoActiveCommand()).thenReturn(Completable.defer {
            if (active == null) Completable.complete() else Completable.error(IllegalStateException("Unconfirmed"))
        })
        whenever(state.createActiveCommand(any(), anyOrNull(), anyOrNull(), anyOrNull())).thenAnswer {
            val id = it.getArgument<Long>(0)
            val requestedBolus = it.getArgument<Double?>(3)
            Single.fromCallable {
                OmnipodDashPodStateManager.ActiveCommand(
                    nextNumber, 0, historyId = id, sendError = null, basalProgram = null, tempBasal = null, requestedBolus = requestedBolus
                ).also { command -> active = command }
            }
        }
        whenever(state.updateActiveCommand()).thenReturn(Maybe.defer {
            val command = active
            if (command == null || !podAnswers) Maybe.empty() else {
                active = null
                Maybe.just(CommandConfirmed(command, podTakesCommand))
            }
        })
        whenever(history.updateFromState(any())).thenReturn(Completable.complete())
        whenever(history.createRecord(any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull()))
            .thenAnswer {
                val commandType = it.getArgument<OmnipodCommandType>(0)
                val bolusRecord = it.getArgument<BolusRecord?>(4)
                Single.fromCallable {
                    val id = records.size.toLong() + 1
                    val now = System.currentTimeMillis()
                    records[id] = HistoryRecord(id, now, now, commandType, InitialResult.SENT, bolusRecord, null, null, null)
                    id
                }
            }
        whenever(history.getById(any())).thenAnswer { records.getValue(it.getArgument(0)) }
    }

    @Test
    fun `an unanswered temp basal cancel reports failure and remains pending`() = runBlocking<Unit> {
        podAnswers = false
        val message = "Cancel temp basal result is uncertain"
        whenever(rh.gs(R.string.cancel_temp_basal_result_is_uncertain)).thenReturn(message)
        whenever(state.tempBasalActive).thenReturn(true)
        whenever(state.deliveryStatus).thenReturn(DeliveryStatus.TEMP_BASAL_ACTIVE)
        val pumpState = sync.expectedPumpState()
        val tempBasal = PumpSync.PumpState.TemporaryBasal(
            60_000L, 30 * 60_000L, 1.0, true, PumpSync.TemporaryBasalType.NORMAL, 42L, 42L
        )
        whenever(sync.expectedPumpState()).thenReturn(pumpState.copy(temporaryBasal = tempBasal))
        whenever(manager.stopTempBasal(any())).thenReturn(podAnswer())

        val result = plugin.cancelTempBasal(true)

        assertUnconfirmed(result, OmnipodCommandType.CANCEL_TEMPORARY_BASAL, message)
        verify(sync, never()).syncStopTemporaryBasalWithPumpId(any(), any(), any(), any(), any())
    }

    @Test
    fun `an unanswered silence alerts command reports failure and remains pending`() {
        podAnswers = false
        val message = "The Pod did not confirm the command"
        whenever(rh.gs(R.string.command_not_confirmed)).thenReturn(message)
        val alerts = EnumSet.of(AlertType.EXPIRATION)
        whenever(state.activeAlerts).thenReturn(alerts)
        whenever(manager.silenceAlerts(alerts)).thenReturn(podAnswer())

        val result = plugin.executeCustomCommand(CommandSilenceAlerts())

        assertUnconfirmed(result, OmnipodCommandType.ACKNOWLEDGE_ALERTS, message)
    }

    @Test
    fun `an unanswered resume delivery reports failure and remains pending`() {
        podAnswers = false
        val message = "Resume delivery is unconfirmed"
        whenever(rh.gs(R.string.unconfirmed_resumedelivery_command_please_refresh_pod_status)).thenReturn(message)
        whenever(state.deliveryStatus).thenReturn(DeliveryStatus.SUSPENDED)
        whenever(state.isSuspended).thenReturn(true)
        whenever(manager.setBasalProgram(any(), any())).thenReturn(podAnswer())

        val result = plugin.executeCustomCommand(CommandResumeDelivery())

        assertUnconfirmed(result, OmnipodCommandType.RESUME_DELIVERY, message)
    }

    private fun assertUnconfirmed(result: PumpEnactResult, commandType: OmnipodCommandType, message: String) {
        assertThat(result.success).isFalse()
        assertThat(result.enacted).isFalse()
        assertThat(result.comment).isEqualTo(message)
        val pending = requireNotNull(active)
        assertThat(records.getValue(pending.historyId).commandType).isEqualTo(commandType)
    }

    @Test
    fun `a confirmed alert settings write records the settings without a retry`() = runBlocking<Unit> {
        stubAlertSettingsWrite()

        val result = plugin.executeCustomCommand(CommandUpdateAlertConfiguration())

        assertThat(result.success).isTrue()
        assertThat(result.enacted).isTrue()
        verify(state).updateExpirationAlertSettings(any(), any(), any(), any())
        verify(state).updateLowReservoirAlertSettings(any(), any())
        verify(queue, never()).customCommand(any<CommandUpdateAlertConfiguration>())
    }

    @Test
    fun `a lost alert settings reply stays pending until a status read queues a retry`() = runBlocking<Unit> {
        stubAlertSettingsWrite()

        loseAlertSettingsReply()
        verify(queue, never()).customCommand(any<CommandUpdateAlertConfiguration>())
        settleAlertSettingsByStatus()

        assertThat(active).isNull()
        verify(state, never()).updateExpirationAlertSettings(any(), any(), any(), any())
        verify(state, never()).updateLowReservoirAlertSettings(any(), any())
        verify(queue).customCommand(any<CommandUpdateAlertConfiguration>())
    }

    @Test
    fun `alert settings retries stop after three and a confirmed write resets the limit`() = runBlocking<Unit> {
        stubAlertSettingsWrite()
        repeat(4) {
            loseAlertSettingsReply()
            settleAlertSettingsByStatus()
        }
        verify(queue, times(3)).customCommand(any<CommandUpdateAlertConfiguration>())

        assertThat(plugin.executeCustomCommand(CommandUpdateAlertConfiguration()).success).isTrue()
        loseAlertSettingsReply()
        settleAlertSettingsByStatus()

        verify(queue, times(4)).customCommand(any<CommandUpdateAlertConfiguration>())
    }

    private fun stubAlertSettingsWrite() {
        whenever(state.expiry).thenReturn(ZonedDateTime.now().plusHours(48))
        whenever(rh.gs(R.string.alert_settings_not_confirmed)).thenReturn("The Pod did not confirm the alert settings.")
        whenever(state.updateExpirationAlertSettings(any(), any(), any(), any())).thenReturn(Completable.complete())
        whenever(state.updateLowReservoirAlertSettings(any(), any())).thenReturn(Completable.complete())
        whenever(manager.programAlerts(any())).thenReturn(Observable.defer<PodEvent> {
            if (podAnswers) podAnswer() else Observable.error(IllegalStateException("Lost alert settings reply"))
        })
    }

    private fun loseAlertSettingsReply() {
        podAnswers = false
        val result = plugin.executeCustomCommand(CommandUpdateAlertConfiguration())
        assertThat(result.success).isFalse()
        assertThat(result.enacted).isFalse()
        assertThat(result.comment).isEqualTo("The Pod did not confirm the alert settings.")
        assertThat(active).isNotNull()
    }

    private suspend fun settleAlertSettingsByStatus() {
        podAnswers = true
        plugin.getPumpStatus("KeepAlive")
    }

    @Test
    fun `a confirmed running temp basal clears a stale no-delivery record`() = runBlocking<Unit> {
        givenNoDeliveryRecord(DeliveryStatus.TEMP_BASAL_ACTIVE)
        whenever(rh.gs(R.string.temp_basal_out_of_sync)).thenReturn("out of sync")
        whenever(rh.gs(R.string.cancelling_temp_basal_might_have_failed)).thenReturn("cancel uncertain")
        whenever(sync.syncStopTemporaryBasalWithPumpId(any(), any(), any(), any(), any())).thenReturn(false)
        whenever(sync.syncStopTemporaryBasalWithPumpId(any(), eq(42L), any(), any(), any())).thenReturn(true)
        whenever(manager.stopTempBasal(any())).thenReturn(podAnswer())

        plugin.getPumpStatus("KeepAlive")

        verify(sync).syncStopTemporaryBasalWithPumpId(any(), eq(42L), any(), any(), any())
        verify(manager).stopTempBasal(any())
        verify(state).tempBasal = null
        assertThat(active).isNull()
    }

    @Test
    fun `an unanswered status read preserves the no-delivery record despite cached temp basal status`() = runBlocking<Unit> {
        givenNoDeliveryRecord(DeliveryStatus.TEMP_BASAL_ACTIVE)
        whenever(manager.getStatus(any())).thenReturn(podAnswer())

        assertNoDeliveryRecordPreserved()
    }

    @Test
    fun `a running temp basal preserves its matching no-delivery record`() = runBlocking<Unit> {
        givenNoDeliveryRecord(DeliveryStatus.TEMP_BASAL_ACTIVE)
        whenever(state.tempBasal).thenReturn(OmnipodDashPodStateManager.TempBasal(60_000L, 0.0, 30))

        assertNoDeliveryRecordPreserved()
    }

    @Test
    fun `a suspended pod preserves its no-delivery record`() = runBlocking<Unit> {
        givenNoDeliveryRecord(DeliveryStatus.SUSPENDED)
        whenever(state.isSuspended).thenReturn(true)

        assertNoDeliveryRecordPreserved()
    }

    @Test
    fun `a faulted pod preserves its no-delivery record even with a temp basal status`() = runBlocking<Unit> {
        givenNoDeliveryRecord(DeliveryStatus.TEMP_BASAL_ACTIVE)
        whenever(state.isPodKaput).thenReturn(true)

        assertNoDeliveryRecordPreserved()
    }

    private suspend fun givenNoDeliveryRecord(deliveryStatus: DeliveryStatus) {
        val record = PumpSync.PumpState.TemporaryBasal(
            60_000L, 30 * 60_000L, 0.0, true, PumpSync.TemporaryBasalType.PUMP_SUSPEND, 42L, 42L
        )
        whenever(sync.expectedPumpState()).thenReturn(PumpSync.PumpState(record, null, null, null, "12345"))
        whenever(state.deliveryStatus).thenReturn(deliveryStatus)
        val reply = PodEvent.ResponseReceived(mock<GetStatusCommand>(), mock<DefaultStatusResponse>())
        whenever(manager.getStatus(any())).thenReturn(Observable.just<PodEvent>(reply))
    }

    private suspend fun assertNoDeliveryRecordPreserved() {
        plugin.getPumpStatus("KeepAlive")

        verify(sync, never()).syncStopTemporaryBasalWithPumpId(any(), any(), any(), any(), any())
        verify(manager, never()).stopTempBasal(any())
    }

    @Test
    fun `an idle status read skips command history and reconciliation`() = runBlocking<Unit> {
        plugin.getPumpStatus("KeepAlive")

        verify(manager).getStatus(ResponseType.StatusResponseType.DEFAULT_STATUS_RESPONSE)
        verify(history, never()).updateFromState(any())
        verify(state, never()).updateActiveCommand()
    }

    @Test
    fun `a status read reconciles a pending command`() = runBlocking<Unit> {
        val now = System.currentTimeMillis()
        records[1] = HistoryRecord(1, now, now, OmnipodCommandType.PLAY_TEST_BEEP, InitialResult.SENT, null, null, null, null)
        active = OmnipodDashPodStateManager.ActiveCommand(
            nextNumber, 0, historyId = 1, sendError = null, basalProgram = null, tempBasal = null, requestedBolus = null
        )

        plugin.getPumpStatus("KeepAlive")

        verify(manager).getStatus(ResponseType.StatusResponseType.DEFAULT_STATUS_RESPONSE)
        verify(history).updateFromState(state)
        verify(state).updateActiveCommand()
        verify(history).getById(1)
        assertThat(active).isNull()
    }

    @Test
    fun `a fresh status reply clears a Dash sequence collision before programming`() {
        whenever(state.sequenceNumberOfLastProgrammingCommand).thenReturn(0)
        val read = ResponseType.StatusResponseType.DEFAULT_STATUS_RESPONSE
        val reply = PodEvent.ResponseReceived(mock<GetStatusCommand>(), mock<DefaultStatusResponse>())
        whenever(manager.getStatus(read)).thenReturn(Observable.defer<PodEvent> {
            assertThat(active).isNull()
            assertThat(records).isEmpty()
            nextNumber = 2
            Observable.just(reply)
        })
        val sentSequences = mutableListOf<Short>()
        whenever(manager.playBeep(any())).thenReturn(podAnswer().doOnSubscribe {
            sentSequences += requireNotNull(active).sequence
        })

        val result = plugin.executeCustomCommand(CommandPlayTestBeep())

        assertThat(result.success).isTrue()
        assertThat(result.enacted).isTrue()
        verify(manager).getStatus(read)
        assertThat(sentSequences).containsExactly(2.toShort())
    }

    @Test
    fun `a failed status read leaves a colliding Dash bolus unsent and unrecorded`() = runBlocking<Unit> {
        whenever(state.sequenceNumberOfLastProgrammingCommand).thenReturn(0)
        val read = ResponseType.StatusResponseType.DEFAULT_STATUS_RESPONSE
        whenever(manager.getStatus(read)).thenReturn(Observable.error(IllegalStateException("Lost status reply")))
        var bolusSent = false
        whenever(manager.bolus(any(), any(), any())).thenReturn(podAnswer().doOnSubscribe { bolusSent = true })

        val result = plugin.deliverTreatment(DetailedBolusInfo().also { it.insulin = 0.05 })

        assertThat(result.success).isFalse()
        assertThat(result.enacted).isFalse()
        verify(manager).getStatus(read)
        assertThat(bolusSent).isFalse()
        assertThat(records).isEmpty()
        assertThat(active).isNull()
    }

    @Test
    fun `a status reply that leaves the Dash sequence colliding does not permit programming`() {
        whenever(state.sequenceNumberOfLastProgrammingCommand).thenReturn(0)
        val reply = PodEvent.ResponseReceived(mock<GetStatusCommand>(), mock<DefaultStatusResponse>())
        whenever(manager.getStatus(any())).thenReturn(Observable.just<PodEvent>(reply))
        var beepSent = false
        whenever(manager.playBeep(any())).thenReturn(podAnswer().doOnSubscribe { beepSent = true })

        val result = plugin.executeCustomCommand(CommandPlayTestBeep())

        assertThat(result.success).isFalse()
        assertThat(beepSent).isFalse()
        assertThat(records).isEmpty()
    }

    @Test
    fun `a Dash command reply refreshes published pump values without another status read`() {
        val reply = PodEvent.ResponseReceived(mock(), mock<DefaultStatusResponse>())
        whenever(manager.playBeep(any())).thenReturn(Observable.defer<PodEvent> {
            whenever(state.pulsesRemaining).thenReturn(904)
            whenever(state.lastUpdatedSystem).thenReturn(12_345L)
            whenever(state.lastBolus).thenReturn(
                OmnipodDashPodStateManager.LastBolus(10_000L, 1.0, 0.0, true, 9L, BolusType.DEFAULT)
            )
            Observable.just(reply)
        })
        assertThat(plugin.reservoirLevel.value.cU).isEqualTo(0.0)
        assertThat(plugin.lastBolusTime.value).isNull()
        assertThat(plugin.lastDataTime.value).isEqualTo(0L)

        val result = plugin.executeCustomCommand(CommandPlayTestBeep())

        assertThat(result.success).isTrue()
        assertThat(plugin.reservoirLevel.value.cU).isWithin(0.00001).of(45.2)
        assertThat(plugin.lastBolusTime.value).isEqualTo(10_000L)
        assertThat(plugin.lastBolusAmount.value?.cU).isEqualTo(1.0)
        assertThat(plugin.lastDataTime.value).isEqualTo(12_345L)
        verify(manager, never()).getStatus(any())
    }

    @Test
    fun `a test beep with a lost reply reports failure and remains pending`() {
        podAnswers = false
        whenever(rh.gs(R.string.test_beep_not_confirmed)).thenReturn("The Pod did not confirm the test beep.")
        whenever(manager.playBeep(any())).thenReturn(Observable.error(IllegalStateException("Lost beep reply")))

        val result = plugin.executeCustomCommand(CommandPlayTestBeep())

        assertThat(result.success).isFalse()
        assertThat(result.enacted).isFalse()
        assertThat(result.comment).isEqualTo("The Pod did not confirm the test beep.")
        assertThat(active?.historyId).isEqualTo(records.values.single().id)
    }

    @Test
    fun `a confirmed test beep succeeds`() {
        whenever(manager.playBeep(any())).thenReturn(podAnswer())

        val result = plugin.executeCustomCommand(CommandPlayTestBeep())

        assertThat(result.success).isTrue()
        assertThat(result.enacted).isTrue()
        assertThat(active).isNull()
    }

    @Test
    fun `an explicit profile refusal reports failure and clears the active command`() = runBlocking<Unit> {
        whenever(rh.gs(R.string.command_not_taken)).thenReturn("The Pod did not take the command.")
        whenever(manager.suspendDelivery(any())).thenReturn(podAnswer())
        whenever(manager.setBasalProgram(any(), any())).thenReturn(podAnswer().doOnSubscribe { podTakesCommand = false })
        val profile = mock<PumpProfile>()
        whenever(profile.getBasalValues()).thenReturn(arrayOf(Profile.ProfileValue(0, 1.0)))

        val result = plugin.setNewBasalProfile(profile)

        assertThat(result.success).isFalse()
        assertThat(result.enacted).isFalse()
        assertThat(result.comment).isEqualTo("The Pod did not take the command.")
        assertThat(active).isNull()
    }

    @Test
    fun `an explicitly refused bolus reports zero delivery without polling for completion`() = runBlocking<Unit> {
        podTakesCommand = false
        whenever(rh.gs(R.string.command_not_taken)).thenReturn("The Pod did not take the command.")
        whenever(manager.bolus(any(), any(), any())).thenReturn(podAnswer())

        val result = plugin.deliverTreatment(DetailedBolusInfo().also { it.insulin = 0.05 })

        assertThat(result.success).isFalse()
        assertThat(result.enacted).isFalse()
        assertThat(result.bolusDelivered).isEqualTo(0.0)
        assertThat(result.comment).isEqualTo("The Pod did not take the command.")
        assertThat(active).isNull()
        verify(manager, never()).getStatus(any())
    }

    @Test
    fun `an unconfirmed basal profile after a confirmed stop reports that the profile failed`() = runBlocking<Unit> {
        whenever(rh.gs(R.string.failed_to_set_the_new_basal_profile)).thenReturn("Profile failed")
        whenever(rh.gs(R.string.setting_basal_profile_might_have_failed)).thenReturn("Profile might have failed")
        whenever(manager.suspendDelivery(any())).thenReturn(podAnswer())
        whenever(manager.setBasalProgram(any(), any())).thenReturn(podAnswer().doOnSubscribe { podAnswers = false })
        val profile = mock<PumpProfile>()
        whenever(profile.getBasalValues()).thenReturn(arrayOf(Profile.ProfileValue(0, 1.0)))

        val result = plugin.setNewBasalProfile(profile)

        assertThat(result.success).isFalse()
        assertThat(result.enacted).isFalse()
        assertThat(result.comment).isEqualTo("Profile failed")
        assertThat(active?.historyId).isEqualTo(records.values.last().id)
        assertThat(records.values.map { it.commandType })
            .containsExactly(OmnipodCommandType.SUSPEND_DELIVERY, OmnipodCommandType.SET_BASAL_PROFILE).inOrder()
    }

    @Test
    fun `an unconfirmed suspension prevents sending a new basal profile`() = runBlocking<Unit> {
        var profileCommandSent = false
        whenever(rh.gs(R.string.suspend_delivery_is_unconfirmed)).thenReturn("Suspension is unconfirmed")
        whenever(manager.suspendDelivery(any())).thenReturn(podAnswer().doOnSubscribe { podAnswers = false })
        whenever(manager.setBasalProgram(any(), any())).thenReturn(podAnswer().doOnSubscribe { profileCommandSent = true })
        val profile = mock<PumpProfile>()
        whenever(profile.getBasalValues()).thenReturn(arrayOf(Profile.ProfileValue(0, 1.0)))

        val result = plugin.setNewBasalProfile(profile)

        assertThat(result.success).isFalse()
        assertThat(result.enacted).isFalse()
        assertThat(result.comment).isEqualTo("Unconfirmed")
        assertThat(records.values.map { it.commandType }).containsExactly(OmnipodCommandType.SUSPEND_DELIVERY)
        assertThat(profileCommandSent).isFalse()
    }

    @Test
    fun `repeated temp basal cancellations before the first pulse queue single-pulse corrections`() = runBlocking<Unit> {
        val pod = ShortTempBasalPod()
        val queued = Channel<CommandDeliverBasalCorrection>(Channel.UNLIMITED)
        var tempBasal: OmnipodDashPodStateManager.TempBasal? = null
        var lastBolus: OmnipodDashPodStateManager.LastBolus? = null
        var lastCorrectionAt: Long? = null
        val initialPumpState = sync.expectedPumpState()
        whenever(sync.expectedPumpState()).thenAnswer {
            initialPumpState.copy(temporaryBasal = tempBasal?.let {
                PumpSync.PumpState.TemporaryBasal(
                    it.startTime, it.durationInMinutes * 60_000L, it.rate, true,
                    PumpSync.TemporaryBasalType.NORMAL, it.startTime, it.startTime
                )
            })
        }
        whenever(sync.syncStopTemporaryBasalWithPumpId(any(), any(), any(), any(), any())).thenReturn(true)
        whenever(state.deliveryStatus).thenAnswer {
            if (pod.tempBasalRunning) DeliveryStatus.TEMP_BASAL_ACTIVE else DeliveryStatus.BASAL_ACTIVE
        }
        whenever(state.tempBasalActive).thenAnswer { pod.tempBasalRunning }
        whenever(state.lastBolus).thenAnswer { lastBolus }
        doAnswer { tempBasal = it.getArgument(0); Unit }.whenever(state).tempBasal = anyOrNull()
        doAnswer { lastCorrectionAt = pod.elapsedMillis; Unit }.whenever(state).lastBasalCorrectionTime = anyOrNull()
        whenever(state.needsBasalCorrection()).thenAnswer {
            val savedPod = Gson().toJson(
                OmnipodDashPodStateManagerImpl.PodState(
                    activationProgress = ActivationProgress.COMPLETED,
                    podStatus = PodStatus.RUNNING_ABOVE_MIN_VOLUME,
                    pulsesDelivered = pod.deliveredPulses.toShort(),
                    bolusPulsesDelivered = 0, // Basal correction pulses count as basal delivery.
                    basalExpected = pod.expectedUnits,
                    tempBasal = tempBasal,
                    lastBasalCorrectionTime = lastCorrectionAt?.let {
                        System.currentTimeMillis() - (pod.elapsedMillis - it)
                    }
                )
            )
            val snapshotPreferences = mock<Preferences>()
            whenever(snapshotPreferences.getIfExists(DashStringNonPreferenceKey.PodState)).thenReturn(savedPod)
            whenever(snapshotPreferences.get(DashStringNonPreferenceKey.PodState)).thenReturn(savedPod)
            OmnipodDashPodStateManagerImpl(aapsLogger, rxBus, snapshotPreferences).needsBasalCorrection()
        }
        whenever(queue.customCommand(any<CommandDeliverBasalCorrection>())).thenAnswer {
            check(queued.trySend(it.getArgument(0)).isSuccess)
            pumpEnactResultProvider().success(true)
        }
        whenever(manager.setTempBasal(any(), any(), any())).thenAnswer {
            val rate = it.getArgument<Double>(0)
            val durationMinutes = it.getArgument<Short>(1)
            podAnswer().doOnSubscribe { pod.startTempBasal(rate, durationMinutes) }
        }
        whenever(manager.stopTempBasal(any())).thenAnswer {
            podAnswer().doOnSubscribe { pod.cancelTempBasal() }
        }
        whenever(manager.bolus(any(), any(), any())).thenAnswer {
            val units = it.getArgument<Double>(0)
            podAnswer().doOnSubscribe {
                pod.deliverCorrection(units)
                lastBolus = OmnipodDashPodStateManager.LastBolus(
                    pod.elapsedMillis, units, 0.0, true, records.size.toLong(), BolusType.BASAL_CORRECTION
                )
            }
        }
        whenever(rh.gs(R.string.setting_temp_basal_might_have_basal_failed)).thenReturn("Temp basal uncertain")
        whenever(rh.gs(R.string.cancel_temp_basal_result_is_uncertain)).thenReturn("Cancellation uncertain")
        // Preserve the temp basal in the active command so confirmation takes the normal state update path.
        whenever(state.createActiveCommand(any(), anyOrNull(), anyOrNull(), anyOrNull())).thenAnswer {
            val command = OmnipodDashPodStateManager.ActiveCommand(
                nextNumber, 0, historyId = it.getArgument(0), sendError = null, basalProgram = it.getArgument(1),
                tempBasal = it.getArgument(2), requestedBolus = it.getArgument(3)
            )
            Single.fromCallable { command.also { active = it } }
        }

        repeat(3) {
            val start = plugin.setTempBasalAbsolute(2.0, 30, false, PumpSync.TemporaryBasalType.NORMAL)
            assertWithMessage(start.comment).that(start.success && start.enacted).isTrue()
            assertThat(pod.tempBasalRunning).isTrue()
            val before = pod.deliveredPulses
            pod.advanceBy(80_000) // A pulse at 2 U/h takes 90 seconds from the temp basal command.
            assertThat(pod.deliveredPulses).isEqualTo(before)

            val cancel = plugin.cancelTempBasal(true)
            assertWithMessage(cancel.comment).that(cancel.success && cancel.enacted).isTrue()
            assertThat(pod.tempBasalRunning).isFalse()
            val correction = withTimeout(5_000) { queued.receive() }
            val result = plugin.executeCustomCommand(correction)
            assertWithMessage(result.comment).that(result.success && result.enacted).isTrue()

            pod.advanceBy(180_000) // Pass the cooldown and let the normal basal timer run.
        }

        assertThat(pod.corrections).containsExactly(0.05, 0.05, 0.05)
        assertThat(queued.tryReceive().isFailure).isTrue()
        verify(queue, times(3)).customCommand(any<CommandDeliverBasalCorrection>())
    }

    @Test
    fun `a stop during a basal correction does not stop the next bolus`() = runBlocking<Unit> {
        whenever(state.needsBasalCorrection()).thenReturn(true)
        var lastBolus: OmnipodDashPodStateManager.LastBolus? = null
        whenever(state.lastBolus).thenAnswer { lastBolus }
        var bolusCommands = 0
        whenever(manager.bolus(any(), any(), any())).thenAnswer {
            val units = it.getArgument<Double>(0)
            podAnswer().doOnSubscribe {
                bolusCommands++
                // The first one is the basal correction
                if (bolusCommands == 1) plugin.stopBolusDelivering()
                // Given in full by the next status read. Its record is the last one made.
                lastBolus = OmnipodDashPodStateManager.LastBolus(0, units, 0.0, true, records.size.toLong(), BolusType.DEFAULT)
            }
        }
        whenever(manager.stopBolus(any())).thenAnswer { podAnswer() }
        plugin.executeCustomCommand(CommandDeliverBasalCorrection())
        verifyNoInteractions(bolusProgressData)

        val result = plugin.deliverTreatment(DetailedBolusInfo().also { it.insulin = 0.05 })

        assertThat(bolusCommands).isEqualTo(2)
        assertWithMessage(result.comment).that(result.success).isTrue()
        assertThat(result.enacted).isTrue()
        assertThat(result.bolusDelivered).isWithin(0.00001).of(0.05)
    }
}

// The normal basal timer keeps its phase while a temp basal suppresses its pulses. Each temp
// basal starts a fresh timer and any fraction left at cancellation is discarded.
private class ShortTempBasalPod {

    private val pulseUnits = PodConstants.POD_PULSE_BOLUS_UNITS
    private val basalPulseMillis = 90_000L // 2 U/h
    private var tempStart: Long? = null
    private var tempEnd: Long = 0
    private var tempPulseMillis: Long = 0

    var elapsedMillis: Long = 0
        private set
    var deliveredPulses: Int = 0
        private set
    var expectedUnits: Double = 0.0
        private set
    val corrections = mutableListOf<Double>()
    val tempBasalRunning: Boolean get() = tempStart != null

    fun startTempBasal(rate: Double, durationMinutes: Short) {
        check(!tempBasalRunning)
        tempStart = elapsedMillis
        tempEnd = elapsedMillis + durationMinutes * 60_000L
        tempPulseMillis = (pulseUnits * 3_600_000 / rate).toLong()
    }

    fun cancelTempBasal() {
        check(tempBasalRunning)
        tempStart = null
    }

    fun advanceBy(millis: Long) {
        val now = elapsedMillis + millis
        val start = tempStart
        if (start == null) {
            deliveredPulses += (now / basalPulseMillis - elapsedMillis / basalPulseMillis).toInt()
            expectedUnits += millis.toDouble() / basalPulseMillis * pulseUnits
        } else {
            check(now < tempEnd) { "The scenario cancels the temp basal before it expires" }
            deliveredPulses += ((now - start) / tempPulseMillis - (elapsedMillis - start) / tempPulseMillis).toInt()
            expectedUnits += millis.toDouble() / tempPulseMillis * pulseUnits
        }
        elapsedMillis = now
    }

    fun deliverCorrection(units: Double) {
        check(units == pulseUnits)
        check(units <= expectedUnits - deliveredPulses * pulseUnits + pulseUnits / 2)
        corrections += units
        deliveredPulses++
    }
}
