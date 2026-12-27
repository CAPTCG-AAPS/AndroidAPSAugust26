package app.aaps.pump.omnipod.common

import app.aaps.pump.omnipod.common.bledriver.pod.definition.isFault
import app.aaps.core.interfaces.pump.PatchPump
import app.aaps.core.interfaces.pump.PendingPatchChange
import androidx.annotation.VisibleForTesting
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.data.model.BS
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.pump.defs.ManufacturerType
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.configuration.ExternalOptions
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5RegistrationData
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.pump.BlePreCheck
import app.aaps.core.interfaces.pump.BolusProgressData
import app.aaps.core.interfaces.pump.DetailedBolusInfo
import app.aaps.core.interfaces.pump.Pump
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.interfaces.pump.PumpPluginBase
import app.aaps.core.interfaces.pump.PumpProfile
import app.aaps.core.interfaces.pump.PumpRate
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.pump.defs.fillFor
import app.aaps.core.interfaces.protection.ProtectionCheck
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.queue.CustomCommand
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.collectResilient
import app.aaps.core.interfaces.utils.Round
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.withCompose
import app.aaps.core.ui.compose.ComposeScreenContent
import app.aaps.core.ui.compose.icons.IcPluginOmnipod
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.pump.omnipod.common.bledriver.comm.O5BleManager
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.MessageIOException
import app.aaps.pump.omnipod.common.bledriver.event.PodEvent
import app.aaps.pump.omnipod.common.bledriver.pod.command.DeactivateCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.base.Command
import app.aaps.pump.omnipod.common.bledriver.pod.response.Response
import app.aaps.pump.omnipod.common.bledriver.pod.command.GetStatusCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.ProgramAlertsCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.ProgramBasalCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.ProgramBeepsCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.ProgramBolusCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.ProgramTempBasalCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.SilenceAlertsCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.StopDeliveryCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.SuspendDeliveryCommand
import app.aaps.pump.omnipod.common.bledriver.pod.definition.ActivationProgress
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlertConfiguration
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlertTrigger
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlertType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.BasalProgram
import app.aaps.pump.omnipod.common.bledriver.pod.definition.BeepRepetitionType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.BeepType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.O5_FIXED_NONCE
import app.aaps.pump.omnipod.common.bledriver.pod.definition.PodConstants
import app.aaps.pump.omnipod.common.bledriver.pod.definition.PodStatus
import app.aaps.pump.omnipod.common.bledriver.pod.definition.ProgramReminder
import app.aaps.pump.omnipod.common.bledriver.pod.response.AlarmStatusResponse
import app.aaps.pump.omnipod.common.bledriver.pod.response.DefaultStatusResponse
import app.aaps.pump.omnipod.common.bledriver.pod.response.PodInfoActivationTimeResponse
import app.aaps.pump.omnipod.common.bledriver.pod.response.PodInfoTriggeredAlertsResponse
import app.aaps.pump.omnipod.common.bledriver.pod.response.ResponseType
import app.aaps.pump.omnipod.common.bledriver.pod.state.O5PodStateManager
import app.aaps.pump.omnipod.common.bledriver.pod.state.basalDrift
import app.aaps.pump.omnipod.common.bledriver.pod.state.basalDelivered
import app.aaps.pump.omnipod.common.bledriver.pod.util.buildO5ExpirationAlerts
import app.aaps.pump.omnipod.common.keys.DashBooleanPreferenceKey
import app.aaps.pump.omnipod.common.keys.O5IntentKey
import app.aaps.pump.omnipod.common.keys.OmnipodBooleanPreferenceKey
import app.aaps.pump.omnipod.common.keys.OmnipodIntPreferenceKey
import app.aaps.pump.omnipod.common.ui.O5CertificateStoreScreen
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
import app.aaps.pump.omnipod.common.ui.compose.OmnipodO5ComposeContent
import app.aaps.pump.omnipod.common.util.mapProfileToBasalProgram
import app.aaps.core.interfaces.di.PumpDriver
import app.aaps.core.interfaces.plugin.PluginBase
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.core.Single
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.rx3.rxCompletable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Date
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.math.ceil
import kotlin.reflect.KClass

/**
 * `Pump`-interface implementation for Omnipod 5 - the missing piece [O5Module]'s doc
 * comment describes. Connects the already-built pairing/BLE/command/persistence layers
 * (see [O5BleManager], [O5PodStateManager]) to AAPS's dosing/control surface.
 *
 * Runs O5 as a manual pod under AAPS's control, identical capabilities to Omnipod Dash -
 * the pod's own onboard automated-delivery mode is never engaged (mirrors
 * [PumpType.OMNIPOD_DASH]'s capability fields).
 *
 * Every dose-affecting command (bolus, temp basal, basal program) records a
 * [O5PodStateManager.pendingDoseCommand] marker *before* sending, and clears it only once
 * the outcome is confirmed. If the BLE response never arrives, the marker survives (it's
 * part of the persisted pod state) and [reconcilePendingDose] - run at the end of every
 * [getPumpStatus] call, including the periodic [statusChecker] heartbeat - resolves it on
 * the next successful status read. This is what makes an uncertain delivery outcome
 * recoverable instead of silently lost; see [O5PodStateManager]'s class doc for why this
 * doesn't need a Dash-style persisted command ledger to do so.
 */
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@PumpDriver
@IntKey(1085)
@SingleIn(AppScope::class)
class O5PumpPlugin @Inject constructor(
    aapsLogger: AAPSLogger,
    override val rh: ResourceHelper,
    preferences: Preferences,
    commandQueue: CommandQueue,
    private val bleManager: O5BleManager,
    private val podStateManager: O5PodStateManager,
    private val pumpSync: PumpSync,
    notificationManager: NotificationManager,
    private val pumpEnactResultProvider: () -> PumpEnactResult,
    private val bolusProgressData: BolusProgressData,
    private val protectionCheck: ProtectionCheck,
    private val blePreCheck: BlePreCheck,
    private val config: Config
) : PumpPluginBase(
    pluginDescription = PluginDescription()
        .mainType(PluginType.PUMP)
        .composeContent { plugin ->
            OmnipodO5ComposeContent(
                pluginName = rh.gs(R.string.omnipod_5_name),
                protectionCheck = protectionCheck,
                blePreCheck = blePreCheck,
                rh = rh,
                bleManager = bleManager,
                pendingPatchChange = (plugin as O5PumpPlugin).pendingPatchChange
            )
        }
        .icon(IcPluginOmnipod)
        .pluginName(TextRef.AndroidRes(R.string.omnipod_5_name))
        .description(TextRef.AndroidRes(R.string.omnipod_5_pump_description)),
    ownPreferences = OmnipodBooleanPreferenceKey.entries + OmnipodIntPreferenceKey.entries + DashBooleanPreferenceKey.entries + O5IntentKey.entries,
    aapsLogger, rh, preferences, commandQueue, notificationManager
), Pump, PatchPump {

    internal val pendingPatchChange = PendingPatchChange()

    override fun requestPatchChange() = pendingPatchChange.request()

    /** Scopes the alert-preference observer started in [onStart]; cancelled in [onStop]. */
    private var scope: CoroutineScope? = null

    @Volatile private var bolusCanceled = false
    @Volatile private var bolusDeliveryInProgress = false
    @Volatile private var stopConnecting: CountDownLatch? = null

    private var statusChecker: Job? = null
    private val commandMutex = Mutex()

    /** Wall-clock time the standing pod warnings may next be re-checked. See [updatePodWarnings]. */
    private var nextPodWarningCheck = 0L

    /** Lets a test ask for the next [updatePodWarnings] call to run rather than waiting 15 minutes. */
    @get:VisibleForTesting
    internal var nextPodWarningCheckForTest: Long
        get() = nextPodWarningCheck
        set(value) { nextPodWarningCheck = value }

    companion object {

        private const val BOLUS_RETRY_INTERVAL_MS = 2000L
        private const val BOLUS_RETRIES = 5
        private const val STATUS_CHECK_INTERVAL_MS = 60L * 1000
        private const val RESERVOIR_OVER_50_UNITS_DEFAULT = 75.0

        private const val FIXED_NONCE = O5_FIXED_NONCE

        /** Matches Dash's fixed pulse-delay constant for bolus delivery pacing - a
         *  pod-firmware-level property of the shared command layer. */
        private const val BOLUS_DELAY_BETWEEN_PULSES_EIGHTH_SECONDS: Byte = 16

        /** How often the standing pod warnings are re-checked - same spacing the Dash driver uses. */
        private const val POD_WARNING_INTERVAL_MS = 15 * 60 * 1000L

        private val pumpDescription = PumpDescription().fillFor(PumpType.OMNIPOD_5)
    }

    /**
     * (Re)starts the 60s [statusChecker] tick. Called wherever a dose-affecting command records a
     * pending marker, so an unconfirmed dose is reconciled promptly instead of waiting for the next
     * loop-driven read. The tick self-stops once the marker clears.
     */
    @Synchronized
    private fun armStatusChecker() {
        statusChecker?.cancel()
        statusChecker = scope?.launch {
            while (podStateManager.pendingDoseCommand != null) {
                delay(STATUS_CHECK_INTERVAL_MS)
                refreshStatusOnUnacknowledgedCommands()
            }
        }
    }

    /**
     * Queues one status read when a dose-affecting command was left unconfirmed.
     *
     * The periodic tick used to call `getPumpStatus` unconditionally, which forced a BLE connect
     * every 60s for the life of the plugin and drained the phone battery. Routine polling is
     * already driven by the loop cycle and `KeepAliveWorker` (as it is for Dash), so the pod can
     * stay disconnected between cycles; this only reaches out when
     * [O5PodStateManager.pendingDoseCommand] survived, which is what makes an uncertain delivery
     * outcome recoverable rather than silently lost. The queued read routes through
     * [getPumpStatus], which runs reconciliation at the end.
     *
     * Mirrors `OmnipodDashPumpPlugin.refreshStatusOnUnacknowledgedCommands`.
     */
    private suspend fun refreshStatusOnUnacknowledgedCommands() {
        if (podStateManager.activationProgress == ActivationProgress.COMPLETED &&
            podStateManager.pendingDoseCommand != null &&
            commandQueue.size() == 0 &&
            commandQueue.performing() == null
        ) {
            commandQueue.readStatus(rh.gs(R.string.omnipod_5_unconfirmed_command))
        }
    }

    override suspend fun onStart() {
        super.onStart()
        val newScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        synchronized(this) { scope = newScope }
        if (podStateManager.pendingDoseCommand != null) armStatusChecker()
        // Push the pod's alert configuration as soon as any alert preference changes. Without
        // this nothing ever raises CommandUpdateAlertConfiguration, so edits to the expiration
        // or low-reservoir settings sat in preferences and never reached the pod. drop(1) skips
        // the replayed current value, which would otherwise fire a command on every start.
        // Mirrors OmnipodDashPumpPlugin.
        merge(
            preferences.observe(OmnipodBooleanPreferenceKey.ExpirationReminder).drop(1).map {},
            preferences.observe(OmnipodIntPreferenceKey.ExpirationReminderHours).drop(1).map {},
            preferences.observe(OmnipodBooleanPreferenceKey.ExpirationAlarm).drop(1).map {},
            preferences.observe(OmnipodIntPreferenceKey.ExpirationAlarmHours).drop(1).map {},
            preferences.observe(OmnipodBooleanPreferenceKey.LowReservoirAlert).drop(1).map {},
            preferences.observe(OmnipodIntPreferenceKey.LowReservoirAlertUnits).drop(1).map {},
        ).collectResilient(newScope, aapsLogger, LTag.PUMP) { commandQueue.customCommand(CommandUpdateAlertConfiguration()) }
        O5RegistrationData.registrationChanges.collectResilient(newScope, aapsLogger, LTag.PUMP) {
            updateMissingCertificateAlert()
        }
    }

    override suspend fun onStop() {
        super.onStop()
        synchronized(this) {
            scope?.cancel()
            scope = null
            statusChecker = null
        }
        notificationManager.dismiss(NotificationId.OMNIPOD_5_CERTIFICATE_MISSING)
    }

    // -- connection lifecycle -------------------------------------------------------------

    /**
     * True while there is a pod AAPS can dose with.
     *
     * Activation progress alone is not enough: it only ever moves forward, and is cleared when a
     * new pod is paired, so a faulted, deactivated or expired pod kept reporting the pump as
     * ready. The Dash driver answers this from the pod status (`isPodRunning`) for the same
     * reason. Pod status is not used directly here because it is null until the first status poll
     * of an app run, which would report a perfectly good pod as uninitialised after every restart.
     */
    override fun isInitialized(): Boolean =
        podStateManager.activationProgress == ActivationProgress.COMPLETED && !podStateManager.isPodKaput
    override fun isSuspended(): Boolean = podStateManager.deliverySuspended

    // isBusy() gates the ENTIRE command queue, including custom commands like
    // CommandPairNewPod (see QueueWorker's isBusy() check) - NOT_STARTED is deliberately
    // excluded so pairing itself is never blocked (that's the step that transitions out of
    // NOT_STARTED). Only an activation already in progress blocks the queue, matching Dash's
    // ActivationProgress-based isBusy(). O5OmnipodWizardViewModel calls bleManager/command
    // classes directly (not via CommandQueue), so this gate never blocks its own steps.
    override fun isBusy(): Boolean =
        podStateManager.activationProgress != ActivationProgress.NOT_STARTED &&
            podStateManager.activationProgress.isBefore(ActivationProgress.COMPLETED)

    override fun isConnected(): Boolean =
        podStateManager.ltk == null ||
            podStateManager.bluetoothConnectionState == O5PodStateManager.BluetoothConnectionState.CONNECTED

    override fun isConnecting(): Boolean = stopConnecting != null

    override fun isHandshakeInProgress(): Boolean =
        stopConnecting != null &&
            podStateManager.bluetoothConnectionState == O5PodStateManager.BluetoothConnectionState.CONNECTED

    override fun finishHandshaking() {}

    override fun connect(reason: String) {
        aapsLogger.info(LTag.PUMP, "O5 connect reason=$reason")
        podStateManager.bluetoothConnectionState = O5PodStateManager.BluetoothConnectionState.CONNECTING
        synchronized(this) {
            stopConnecting?.let {
                aapsLogger.warn(LTag.PUMP, "O5 already connecting: $it")
                return
            }
            stopConnecting = CountDownLatch(1)
        }
        thread(start = true, name = "O5ConnectionThread") {
            try {
                stopConnecting?.let { latch ->
                    bleManager.connect(latch).ignoreElements().blockingAwait()
                }
            } catch (e: Exception) {
                aapsLogger.info(LTag.PUMPCOMM, "O5 connect error=$e")
            } finally {
                synchronized(this) { stopConnecting = null }
            }
        }
    }

    override fun disconnect(reason: String) {
        aapsLogger.info(LTag.PUMP, "O5 disconnect reason=$reason")
        stopConnecting?.countDown()
        bleManager.disconnect(false)
    }

    override fun stopConnecting() {
        aapsLogger.info(LTag.PUMP, "O5 stopConnecting")
        stopConnecting?.countDown()
        bleManager.disconnect(true)
    }

    // -- status polling + uncertain-delivery reconciliation --------------------------------

    override suspend fun getPumpStatus(reason: String) = commandMutex.withLock {
        readPumpStatus(reason)
    }

    private suspend fun readPumpStatus(reason: String) {
        aapsLogger.debug(LTag.PUMP, "O5 getPumpStatus reason=$reason")
        if (podStateManager.ltk == null) {
            // Not paired yet - nothing to read, but AAPS still needs to be told that no
            // insulin is being delivered.
            syncStoppedDelivery(endSuspensionRecord = false)
            updatePodWarnings()
            return
        }
        try {
            readDefaultStatus(requireResponse = true).blockingAwait()
            reconcilePendingDose()
            endStaleTempBasal()
            fetchStatusDiagnostics().blockingAwait()
            checkPodFault()
            // Self-healing preference sync: cheap no-op when nothing changed (see
            // updateAlertConfiguration()'s syncedAlertSettings guard), so piggybacking on
            // every status poll picks up a preference change within one poll cycle without
            // needing a dedicated Flow-based watcher.
            updateAlertConfiguration()
        } catch (e: Exception) {
            aapsLogger.error(LTag.PUMP, "Error in O5 getPumpStatus", e)
        }
        // Outside the try on purpose: a pod that is gone is exactly the case where the read
        // above fails, and also the case where this matters most.
        // Ending an existing record on a poll belongs to endStaleTempBasal after a reply.
        syncStoppedDelivery(endSuspensionRecord = false)
        updatePodWarnings()
        syncPumpFlows()
    }

    /**
     * Posts the standing pod warnings: no pod to dose with, delivery suspended, and the pod
     * running against a different time zone than the phone. Each one is dismissed again as soon
     * as it no longer applies. Mirrors `OmnipodDashPumpPlugin.updatePodWarnings()`.
     *
     * Dash runs this from a tick that never stops. O5's tick stops as soon as there is nothing
     * left to reconcile, on purpose, so this rides on the status poll instead - the warnings
     * follow the loop's polling rather than a clock of their own. Re-checked at most every
     * [POD_WARNING_INTERVAL_MS], the same spacing Dash uses.
     *
     * Internal (rather than private) to allow unit testing within this module.
     */
    internal fun updatePodWarnings() {
        updateMissingCertificateAlert()
        if (System.currentTimeMillis() < nextPodWarningCheck) return
        nextPodWarningCheck = System.currentTimeMillis() + POD_WARNING_INTERVAL_MS

        if (!isInitialized()) {
            notificationManager.post(NotificationId.OMNIPOD_POD_NOT_ATTACHED, rh.gs(R.string.omnipod_common_pod_status_no_active_pod))
            // The pod-level warnings below say nothing useful without a pod.
            notificationManager.dismiss(NotificationId.OMNIPOD_POD_SUSPENDED)
            notificationManager.dismiss(NotificationId.OMNIPOD_TIME_OUT_OF_SYNC)
            return
        }
        notificationManager.dismiss(NotificationId.OMNIPOD_POD_NOT_ATTACHED)

        if (podStateManager.deliverySuspended) {
            notificationManager.post(NotificationId.OMNIPOD_POD_SUSPENDED, rh.gs(R.string.omnipod_common_alert_delivery_suspended))
        } else {
            notificationManager.dismiss(NotificationId.OMNIPOD_POD_SUSPENDED)
        }

        // Checked even while suspended: a suspended pod can be in the wrong time zone too, and
        // the wrong basal rate would start running the moment delivery resumes. Dash only checks
        // this while delivery is running, and never takes the warning down again.
        if (!podStateManager.sameTimeZone) {
            notificationManager.post(NotificationId.OMNIPOD_TIME_OUT_OF_SYNC, rh.gs(R.string.omnipod_common_error_time_out_of_sync))
        } else {
            notificationManager.dismiss(NotificationId.OMNIPOD_TIME_OUT_OF_SYNC)
        }
    }

    internal fun updateMissingCertificateAlert() {
        val controllerId = podStateManager.controllerId
        val notification = NotificationId.OMNIPOD_5_CERTIFICATE_MISSING
        if (controllerId != null && podStateManager.podId != null && podStateManager.ltk != null &&
            !podStateManager.isPodKaput && !O5RegistrationData.contains(controllerId)
        ) {
            val formattedId = "0x" + controllerId.toString(16).uppercase().padStart(8, '0')
            notificationManager.post(notification, TextRef.AndroidRes(R.string.omnipod_5_alert_certificate_missing, listOf(formattedId)))
        } else {
            notificationManager.dismiss(notification)
        }
    }

    /**
     * Records a zero-rate temporary basal while the pod is not delivering, so AAPS stops
     * counting the basal program as insulin that actually went in.
     *
     * Without this, a faulted, deactivated, suspended or not-yet-activated pod leaves AAPS
     * believing the basal program is still running. Insulin on board then includes insulin the
     * pod never delivered, and the loop corrects less than it should. Mirrors what the Dash
     * driver does in `OmnipodDashPumpPlugin.checkPodKaput`, `createFakeTBRWhenNoActivePod` and
     * `suspendDeliveryIfActive` - the three places it covers between them.
     *
     * Suspension is included because `Pump.isSuspended` only stops the loop from dosing; it does
     * not stop AAPS from counting the basal program as insulin that went in.
     *
     * The zero basal is written for a whole pod lifetime, and re-checked on every status poll:
     * repeated polls retain an existing pump-suspend record. On a fault, a loop zero basal is replaced
     * with a pump-suspend record. Starting a new pod replaces it with that pod's real basal.
     *
     * Internal (rather than private) to allow unit testing within this module.
     */
    internal suspend fun syncStoppedDelivery(endSuspensionRecord: Boolean = true, stoppedAt: Long = System.currentTimeMillis()) {
        val podFaulted = podStateManager.isPodKaput
        val delivering = podStateManager.activationProgress == ActivationProgress.COMPLETED &&
            !podFaulted &&
            !podStateManager.deliverySuspended
        val runningTempBasal = pumpSync.expectedPumpState().temporaryBasal
        if (delivering) {
            // A pod is delivering again, so end our own zero basal if it somehow outlived the
            // pod it was written for. Activating a pod normally ends it already (the wizard's
            // pumpSync.connectNewPump() stops whatever is running), so this only catches a pod
            // that started delivering by some other route. Only ever ends PUMP_SUSPEND records,
            // which only this driver writes - a zero temporary basal asked for by the loop has
            // a different type and must be left alone.
            if (endSuspensionRecord &&
                podStateManager.pendingDoseCommand == null &&
                runningTempBasal != null &&
                runningTempBasal.rate == 0.0 &&
                runningTempBasal.type == PumpSync.TemporaryBasalType.PUMP_SUSPEND
            ) {
                aapsLogger.info(LTag.PUMP, "O5 pod is delivering again - ending the zero temporary basal")
                pumpSync.syncStopTemporaryBasalWithPumpId(
                    timestamp = System.currentTimeMillis(),
                    endPumpId = System.currentTimeMillis(),
                    pumpType = PumpType.OMNIPOD_5,
                    pumpSerial = runningTempBasal.pumpSerial
                )
            }
            return
        }
        if (runningTempBasal?.rate == 0.0 &&
            (!podFaulted || runningTempBasal.type == PumpSync.TemporaryBasalType.PUMP_SUSPEND)
        ) return
        aapsLogger.info(LTag.PUMP, "O5 pod is not delivering - recording a zero temporary basal")
        pumpSync.syncTemporaryBasalWithPumpId(
            timestamp = stoppedAt,
            rate = PumpRate(0.0),
            duration = T.mins(PodConstants.MAX_POD_LIFETIME.toMinutes()).msecs(),
            isAbsolute = true,
            type = PumpSync.TemporaryBasalType.PUMP_SUSPEND,
            // Not read back anywhere - it only has to be unique.
            pumpId = stoppedAt,
            pumpType = PumpType.OMNIPOD_5,
            pumpSerial = serialNumber()
        )
    }

    /**
     * Posts a user-facing [NotificationId.OMNIPOD_POD_FAULT] alert (with sound) plus a
     * [PumpSync.insertAnnouncement] entry the first time [O5PodStateManager.alarmType]
     * is seen non-null, mirroring Dash's `OmnipodDashPumpPlugin.checkPodKaput()` handling -
     * without this, a faulted O5 pod only shows CRITICAL status on
     * the Omnipod overview screen with no system notification/sound, so a fault could go
     * unnoticed if the user isn't actively looking at that screen. [O5PodStateManager
     * .alarmSynced] makes this idempotent across repeated status polls of the same fault;
     * the notification is skipped (but the announcement/sync flag are not) if a pod
     * deactivation is already queued, since the user is already acting on the fault.
     *
     * Internal (rather than private) to allow unit testing within this module, without
     * needing to drive [getPumpStatus]'s full status-poll chain.
     */
    internal suspend fun checkPodFault() {
        if (podStateManager.alarmSynced) return
        // [O5PodStateManager.isPodKaput] is the trigger, not alarmType. alarmType only ever
        // arrives with an alarm-status response, which the pod sends solely in reply to an
        // explicit request for that page - so gating on it alone meant a faulted pod was never
        // reported at all. podStatus comes back on every routine status poll.
        if (!podStateManager.isPodKaput && podStateManager.alarmType == null) return

        // Faulted but the reason is not known yet - ask for it. Best effort: the request fails
        // by design (an alarm-status reply is a failed command, see CommandReceiveError), but
        // the response is recorded on the way through, which is what populates alarmType.
        if (podStateManager.alarmType == null) {
            try {
                fetchAlarmStatus().blockingAwait()
            } catch (e: Exception) {
                aapsLogger.debug(LTag.PUMP, "O5 could not read the alarm status page: ${e.message}")
            }
        }

        // Fall back to the pod status itself when the fault code could not be read, so the user
        // is still told the pod has stopped rather than told nothing.
        val description = podStateManager.alarmType?.takeIf { it.isFault() }?.toString()
            ?: if (podStateManager.isPodActivationTimeExceeded) {
                rh.gs(R.string.omnipod_common_error_pod_fault_activation_time_exceeded)
            } else {
                null
            }
            ?: podStateManager.podStatus?.toString()
            ?: return

        if (!commandQueue.isCustomCommandInQueue(CommandDeactivatePod::class)) {
            notificationManager.post(
                NotificationId.OMNIPOD_POD_FAULT,
                description,
                sound = AlarmSound.BOLUS_ERROR
            )
        }
        pumpSync.insertAnnouncement(
            error = description,
            pumpId = System.currentTimeMillis(),
            pumpType = PumpType.OMNIPOD_5,
            pumpSerial = serialNumber()
        )
        podStateManager.alarmSynced = true
    }

    /**
     * Reads status page 2, the pod's fault detail, to learn *why* it faulted. Mirrors the Dash
     * driver, which requests this page explicitly - the pod never volunteers it.
     */
    private fun fetchAlarmStatus(): Completable = Completable.defer {
        val cmd = GetStatusCommand.Builder()
            .setUniqueId(requirePodId())
            .setSequenceNumber(podStateManager.msgSequenceNumber.toShort())
            .setStatusResponseType(ResponseType.StatusResponseType.ALARM_STATUS)
            .build()
        sendCommand(cmd, AlarmStatusResponse::class).ignoreElements()
    }

    /**
     * Reconnects to the pod if the BLE link has dropped, then completes. A no-op while the
     * session is up - `O5BleManagerImpl.connect` emits `PodEvent.AlreadyConnected` and
     * completes without sending anything.
     *
     * Guards the stop/status sends that run inside the long bolus-delivery wait, during which
     * the pod routinely drops the link. [O5BleManager.sendCommand] does not connect on its own,
     * so without this a cancel or status poll fails on a dropped link and the bolus keeps
     * running - the pod never receives the stop.
     */
    private fun ensureConnected(): Completable = Completable.defer {
        bleManager.connect().ignoreElements()
    }

    private fun readDefaultStatus(requireResponse: Boolean = false): Completable = ensureConnected().andThen(Completable.defer {
        val cmd = GetStatusCommand.Builder()
            .setUniqueId(requirePodId())
            .setSequenceNumber(podStateManager.msgSequenceNumber.toShort())
            .setStatusResponseType(ResponseType.StatusResponseType.DEFAULT_STATUS_RESPONSE)
            .build()
        val events = sendCommand(cmd, DefaultStatusResponse::class)
        if (requireResponse) {
            requireDefaultStatus(events)
        } else {
            events.ignoreElements()
        }
    })

    private fun requireDefaultStatus(events: Observable<PodEvent>): Completable =
        events.filter { it is PodEvent.ResponseReceived && it.response is DefaultStatusResponse }
            .switchIfEmpty(Observable.error(IllegalStateException("No Omnipod 5 default status response")))
            .ignoreElements()

    private fun fetchStatus(): Completable = readDefaultStatus()
        .andThen(Completable.defer { fetchStatusDiagnostics() })

    private fun fetchStatusDiagnostics(): Completable = fetchActivationTimeIfNeeded()
        .andThen(Completable.defer { fetchTriggeredAlertsIfNeeded() })

    private suspend fun endStaleTempBasal() {
        if (podStateManager.pendingDoseCommand != null || podStateManager.deliverySuspended) return
        if (podStateManager.activationProgress != ActivationProgress.COMPLETED || podStateManager.isPodKaput) return
        val status = podStateManager.deliveryStatus ?: return
        val record = pumpSync.expectedPumpState().temporaryBasal ?: return
        if (record.pumpType != PumpType.OMNIPOD_5) return
        val stale = status.basalActive() ||
            (status.tempBasalActive() && record.type == PumpSync.TemporaryBasalType.PUMP_SUSPEND &&
                record.timestamp != podStateManager.activeTempBasalStartTime)
        if (!stale) return

        aapsLogger.info(LTag.PUMP, "O5 status $status supersedes the recorded temporary basal (${record.type})")
        if (status.basalActive()) {
            podStateManager.activeTempBasalStartTime = null
            podStateManager.activeTempBasalRate = null
            podStateManager.activeTempBasalDurationMinutes = null
        }
        val now = System.currentTimeMillis()
        pumpSync.syncStopTemporaryBasalWithPumpId(now, now, PumpType.OMNIPOD_5, record.pumpSerial)
    }

    /**
     * Status pages 5/1 carry diagnostic data only relevant once something's actually
     * wrong or alerting - fetched conditionally, on top of the default status poll
     * above, rather than on every 15s poll. State is populated as a side effect of
     * [O5BleManager.sendCommand] via [O5BleManagerImpl]'s `recordStatusIfPresent`,
     * same as every other response type, so nothing further is done with the result
     * here - see [O5PodStateManager.podActivatedAt]/[O5PodStateManager.triggeredAlertTimes].
     */
    private fun fetchActivationTimeIfNeeded(): Completable {
        if (podStateManager.alarmType == null || podStateManager.podActivatedAt != null) return Completable.complete()
        val cmd = GetStatusCommand.Builder()
            .setUniqueId(requirePodId())
            .setSequenceNumber(podStateManager.msgSequenceNumber.toShort())
            .setStatusResponseType(ResponseType.StatusResponseType.STATUS_RESPONSE_PAGE_5)
            .build()
        return sendCommand(cmd, PodInfoActivationTimeResponse::class).ignoreElements()
    }

    private fun fetchTriggeredAlertsIfNeeded(): Completable {
        if (podStateManager.activeAlerts?.isNotEmpty() != true) return Completable.complete()
        val cmd = GetStatusCommand.Builder()
            .setUniqueId(requirePodId())
            .setSequenceNumber(podStateManager.msgSequenceNumber.toShort())
            .setStatusResponseType(ResponseType.StatusResponseType.STATUS_RESPONSE_PAGE_1)
            .build()
        return sendCommand(cmd, PodInfoTriggeredAlertsResponse::class).ignoreElements()
    }

    /**
     * Resolves a [O5PodStateManager.pendingDoseCommand] left over from a dose-affecting
     * call whose BLE response never arrived - see this class's doc comment. Called after
     * every successful status read, so an uncertain outcome is recovered automatically
     * rather than only on the next user-triggered action.
     *
     * Decides in the same order OmnipodKit's `PodCommsSession.recoverUnacknowledgedCommand`
     * does:
     *  1. **Authoritative** - the pod reports the sequence number of the last programming
     *     command it accepted ([O5PodStateManager.sequenceNumberOfLastProgrammingCommand]).
     *     If it equals the number this dose was sent with, the pod definitely got it.
     *  2. **Heuristic fallback** - otherwise, a *positive* sign of the delivery actually
     *     running counts as confirmation ([confirmedByDeliveryStatus]).
     *  3. **Otherwise the pod never got the command**, so the marker is dropped without
     *     recording any insulin.
     *
     * Step 3 is why the sequence number matters. With only the delivery-status heuristic, an
     * uncertain bolus that the pod never received looks identical to one that completed - both
     * report "not currently bolusing" - and the old code resolved that ambiguity by assuming
     * delivery, crediting `requestedUnits - bolusPulsesRemaining` as insulin that was never
     * given. That inflates IOB and suppresses later dosing.
     */
    internal suspend fun reconcilePendingDose() {
        val pending = podStateManager.pendingDoseCommand ?: return
        val deliveryStatus = podStateManager.deliveryStatus
        if (pending.type == O5PodStateManager.PendingDoseType.SUSPEND) {
            when {
                deliveryStatus?.suspended() == true -> confirmSuspension(pending)
                deliveryStatus?.basalActive() == true || deliveryStatus?.tempBasalActive() == true ->
                    podStateManager.pendingDoseCommand = null
            }
            return
        }

        if (pending.type == O5PodStateManager.PendingDoseType.TEMP_BASAL_START) {
            when {
                deliveryStatus?.tempBasalActive() == true -> {
                    val rate = pending.requestedRate ?: return
                    val duration = pending.requestedDurationMinutes ?: return
                    recordTempBasal(pending, rate, duration)
                    notificationManager.dismiss(NotificationId.OMNIPOD_TBR_ALERTS)
                }
                deliveryStatus?.basalActive() == true || deliveryStatus?.suspended() == true ->
                    podStateManager.pendingDoseCommand = null
            }
            return
        }

        val podSequence = podStateManager.sequenceNumberOfLastProgrammingCommand
        val sentSequence = pending.sequenceNumber
        if (pending.type == O5PodStateManager.PendingDoseType.BASAL_PROGRAM) {
            // Basal delivery may be from the previous program. Require the sequence of this write.
            if (podSequence != null && sentSequence != null) {
                val matches = (podSequence.toInt() and 0x0f) == (sentSequence.toInt() and 0x0f)
                if (matches && deliveryStatus?.basalActive() == true) {
                    val program = pending.requestedBasalProgram ?: return
                    val offset = pending.basalTimeZoneOffset ?: return
                    confirmBasalProfile(program, offset)
                } else if (!matches && deliveryStatus?.suspended() == true) {
                    podStateManager.pendingDoseCommand = null
                }
            }
            return
        }
        if (pending.matchesBolusStop(podSequence) && deliveryStatus?.bolusDeliveringActive() != true) {
            if (deliveryStatus == null || (!deliveryStatus.basalActive() && !deliveryStatus.tempBasalActive() && !deliveryStatus.suspended())) return
            val requested = pending.requestedUnits ?: return
            val remaining = podStateManager.bolusPulsesRemaining ?: return
            val remainingUnits = remaining * PodConstants.POD_PULSE_BOLUS_UNITS
            if (remainingUnits !in 0.0..(requested + PodConstants.POD_PULSE_BOLUS_UNITS / 2)) return
            // Zero remaining cannot distinguish a finished bolus from one the pod missed.
            // Count the full amount, as upstream does, to avoid treating delivered insulin as absent.
            finalizeBolus(pending, requested - remainingUnits)
            return
        }
        // confirmedByStatus is sticky: once the pod's delivery status showed this dose running,
        // a later pass must not re-read the sequence numbers and decide it was never received.
        val acceptedByPod = pending.confirmedByStatus || podSequence != null && sentSequence != null &&
            (podSequence.toInt() and 0x0f) == (sentSequence.toInt() and 0x0f)

        val confirmedByStatus = confirmedByDeliveryStatus(pending)
        if (!acceptedByPod && !confirmedByStatus) {
            // Only conclude "never received" when the sequence number actually told us so. A
            // pre-existing pending command restored from an older state file has no recorded
            // sequence, and dropping it here would silently discard a dose that may well have
            // been delivered - fall through to the original delivery-status resolution instead.
            if (sentSequence != null && podSequence != null) {
                aapsLogger.info(
                    LTag.PUMP,
                    "O5 pending ${pending.type} was not received by the pod " +
                        "(sent sequence $sentSequence, pod's last programming sequence $podSequence) - recording no delivery"
                )
                // A bolus record was already written for this dose, so cancel it out with a
                // zero-amount record. Without the flag we would write that correction even when
                // no record was ever made, inventing a treatment.
                if (pending.type == O5PodStateManager.PendingDoseType.BOLUS && pending.bolusRecordExpected) {
                    pumpSync.syncBolusWithPumpId(
                        timestamp = pending.startedAt,
                        amount = PumpInsulin(0.0),
                        type = pending.bolusType ?: BS.Type.NORMAL,
                        pumpId = pending.startedAt,
                        pumpType = PumpType.OMNIPOD_5,
                        pumpSerial = serialNumber()
                    )
                }
                podStateManager.pendingDoseCommand = null
                return
            }
        }
        // The sequence numbers do not confirm it, but the delivery status does. Record that so
        // the next pass keeps treating it as accepted, and wait for the bolus to finish.
        if (!acceptedByPod && confirmedByStatus && pending.type == O5PodStateManager.PendingDoseType.BOLUS) {
            podStateManager.pendingDoseCommand = pending.copy(confirmedByStatus = true)
            return
        }

        when (pending.type) {
            O5PodStateManager.PendingDoseType.BOLUS              ->
                if (podStateManager.deliveryStatus?.bolusDeliveringActive() != true) {
                    // No pulse count means the status read did not tell us how much is left, so
                    // there is nothing to reconcile against yet - leave the dose pending.
                    val remainingPulses = podStateManager.bolusPulsesRemaining ?: return
                    val deliveredUnits = (pending.requestedUnits ?: 0.0) -
                        remainingPulses.toInt() * PodConstants.POD_PULSE_BOLUS_UNITS
                    finalizeBolus(pending, deliveredUnits)
                }

            O5PodStateManager.PendingDoseType.TEMP_BASAL_START -> Unit // Settled above using delivery status.

            O5PodStateManager.PendingDoseType.TEMP_BASAL_CANCEL  ->
                if (podStateManager.deliveryStatus?.tempBasalActive() != true) {
                    podStateManager.activeTempBasalStartTime = null
                    podStateManager.activeTempBasalRate = null
                    podStateManager.activeTempBasalDurationMinutes = null
                    podStateManager.pendingDoseCommand = null
                }

            O5PodStateManager.PendingDoseType.BASAL_PROGRAM -> Unit // Settled above using the programming sequence.

            O5PodStateManager.PendingDoseType.SUSPEND -> Unit // Settled above using delivery status.
        }
    }

    /**
     * Clears the way for a new dose-affecting command, returning false if it must not be sent.
     *
     * A [O5PodStateManager.pendingDoseCommand] means an earlier dose may or may not have
     * reached the pod. Issuing another one on top of that risks stacking a second dose onto a
     * first that did land, so this first tries to settle the question the same way OmnipodKit's
     * `PodCommsSession.tryToResolvePendingCommand` does - read status, reconcile, and proceed
     * only if the pending marker actually cleared.
     *
     * Note this resolves rather than merely refuses: in the ordinary case where the pod is
     * reachable again, the status read settles the outcome and the new command goes ahead
     * normally. Refusal is reserved for a pod that still cannot be reached or whose status
     * leaves the earlier dose undecided.
     *
     * Deliberately *not* applied to pod deactivation. Blocking a user from taking a pod off
     * because the driver is unsure about a temp basal is the wrong trade, and deactivation
     * never sets a pending marker of its own.
     */
    private suspend fun pendingDoseResolved(): Boolean {
        val pending = podStateManager.pendingDoseCommand ?: return true
        return try {
            if (pending.type == O5PodStateManager.PendingDoseType.SUSPEND ||
                pending.type == O5PodStateManager.PendingDoseType.TEMP_BASAL_START ||
                pending.type == O5PodStateManager.PendingDoseType.BASAL_PROGRAM
            ) {
                readDefaultStatus(requireResponse = true).blockingAwait()
            } else {
                fetchStatus().blockingAwait()
            }
            reconcilePendingDose()
            val resolved = podStateManager.pendingDoseCommand == null
            if (!resolved) {
                aapsLogger.warn(LTag.PUMP, "O5 refusing new dose command: an earlier dose is still unresolved after a status read")
            }
            resolved
        } catch (e: Exception) {
            aapsLogger.warn(LTag.PUMP, "O5 refusing new dose command: could not read status to resolve the pending dose", e)
            false
        }
    }

    private fun readStatusForRecovery(): Boolean =
        try {
            readDefaultStatus(requireResponse = true).blockingAwait()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            aapsLogger.warn(LTag.PUMP, "O5 could not read status to recover a command", e)
            false
        }

    /**
     * A lost programming command can look accepted if it reused the pod's last four-bit sequence.
     * A fresh status read advances the message sequence before the new command is recorded or sent.
     */
    private fun avoidSequenceClash() {
        if (!hasSequenceClash()) return
        check(readStatusForRecovery() && !hasSequenceClash()) {
            "Could not obtain a distinct Omnipod 5 programming sequence"
        }
    }

    private fun hasSequenceClash(): Boolean {
        val last = podStateManager.sequenceNumberOfLastProgrammingCommand ?: return false
        return (podStateManager.msgSequenceNumber.toInt() and 0x0f) == (last.toInt() and 0x0f)
    }

    private fun unresolvedDoseResult(): PumpEnactResult =
        pumpEnactResultProvider().success(false).enacted(false)
            .comment(rh.gs(R.string.omnipod_5_error_unresolved_dose_pending))

    /**
     * Whether the pod's delivery status positively shows [pending] took effect - the fallback
     * for when the sequence number cannot decide it (mirrors OmnipodKit's
     * `checkCommandAgainstStatus`).
     *
     * Deliberately only ever answers true on a *positive* observation. "Not currently
     * bolusing" is not evidence a bolus happened, so [O5PodStateManager.PendingDoseType.BOLUS]
     * has no fallback at all: a bolus whose sequence number did not match is treated as never
     * received. The cancel cases are the mirror image - delivery having stopped is the
     * positive observation there.
     */
    private fun confirmedByDeliveryStatus(pending: O5PodStateManager.PendingDoseCommand): Boolean {
        val status = podStateManager.deliveryStatus ?: return false
        return when (pending.type) {
            O5PodStateManager.PendingDoseType.BOLUS             -> status.bolusDeliveringActive()
            O5PodStateManager.PendingDoseType.TEMP_BASAL_START  -> status.tempBasalActive()
            O5PodStateManager.PendingDoseType.TEMP_BASAL_CANCEL -> !status.tempBasalActive()
            O5PodStateManager.PendingDoseType.BASAL_PROGRAM     -> false
            O5PodStateManager.PendingDoseType.SUSPEND           -> status.suspended()
        }
    }

    private fun requirePodId(): Int =
        podStateManager.podId?.toInt() ?: throw IllegalStateException("O5 pod not paired")

    // -- basal profile ----------------------------------------------------------------------

    override suspend fun setNewBasalProfile(profile: PumpProfile): PumpEnactResult = commandMutex.withLock {
        programBasalProfile(profile)
    }

    private suspend fun programBasalProfile(profile: PumpProfile): PumpEnactResult {
        // A queued request can outlive the pod status that made it eligible.
        if (podStateManager.isPodKaput) return pumpEnactResultProvider().success(false).enacted(false)
        if (podStateManager.activationProgress != ActivationProgress.COMPLETED) {
            // No pod to write to yet, so this is deferred rather than a real write. Report
            // enacted=false: enacted=true would tell AAPS the pod is running this profile when
            // nothing was sent, and would post PROFILE_SET_OK for a write that never happened.
            // Same guard and same answer as OmnipodDashPumpPlugin.setNewBasalProfile().
            //
            // The test is activation progress, not ltk: between pairing (which sets the key) and
            // the first activation step there is a window where a queued profile write would
            // otherwise be sent into the middle of the activation session.
            return pumpEnactResultProvider().success(true).enacted(false)
        }
        if (!pendingDoseResolved()) return unresolvedDoseResult()
        val basalProgram = mapProfileToBasalProgram(profile, PumpType.OMNIPOD_5)
        val basalBeeps = preferences.get(OmnipodBooleanPreferenceKey.BasalBeepsEnabled)
        return try {
            if (podStateManager.deliveryStatus?.suspended() != true) {
                // Suspending to write the new basal makes the pod beep at once unless we silence
                // it. Gate that beep on the basal-beep setting, the same way Dash does -
                // otherwise every profile change beeps even with beeps turned off.
                sendSuspendDelivery(if (basalBeeps) BeepType.LONG_SINGLE_BEEP else BeepType.SILENT)
            }

            avoidSequenceClash()
            val programmedAt = Date()
            val timeZoneOffset = TimeZone.getDefault().getOffset(programmedAt.time)
            val pending = O5PodStateManager.PendingDoseCommand(
                type = O5PodStateManager.PendingDoseType.BASAL_PROGRAM,
                startedAt = programmedAt.time,
                sequenceNumber = podStateManager.msgSequenceNumber.toShort(),
                requestedBasalProgram = basalProgram,
                basalTimeZoneOffset = timeZoneOffset
            )
            val cmd = ProgramBasalCommand.Builder()
                .setUniqueId(requirePodId())
                .setSequenceNumber(podStateManager.msgSequenceNumber.toShort())
                .setNonce(FIXED_NONCE)
                .setBasalProgram(basalProgram)
                .setProgramReminder(ProgramReminder(atStart = basalBeeps, atEnd = false, atInterval = 0))
                .setCurrentTime(programmedAt)
                .build()
            podStateManager.pendingDoseCommand = pending
            armStatusChecker()
            var mayHaveReachedPod = false
            val receivedProfileReply = try {
                requireDefaultStatus(sendCommand(cmd, DefaultStatusResponse::class).doOnNext { event ->
                    if (event.isCommandSent() || event is PodEvent.ResponseReceived) mayHaveReachedPod = true
                }).blockingAwait()
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!mayHaveReachedPod) {
                    podStateManager.pendingDoseCommand = null
                    throw e
                }
                if (!readStatusForRecovery()) throw e
                reconcilePendingDose()
                if (podStateManager.pendingDoseCommand != null || podStateManager.deliveryStatus?.basalActive() != true) throw e
                false
            }

            if (receivedProfileReply) confirmBasalProfile(basalProgram, timeZoneOffset)
            pumpEnactResultProvider().success(true).enacted(true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            aapsLogger.error(LTag.PUMP, "Error in O5 setNewBasalProfile", e)
            // The pod was suspended to write the new program and the write did not go through,
            // so it may still be suspended. Record that no insulin is being delivered.
            syncStoppedDelivery()
            notifyUncertain(NotificationId.FAILED_UPDATE_PROFILE, rh.gs(R.string.omnipod_5_error_setting_basal_profile_might_have_failed))
            pumpEnactResultProvider().success(false).enacted(false)
        }
    }

    private suspend fun confirmBasalProfile(basalProgram: BasalProgram, timeZoneOffset: Int) {
        podStateManager.basalProgram = basalProgram
        podStateManager.timeZoneOffset = timeZoneOffset
        podStateManager.deliverySuspended = false
        podStateManager.pendingDoseCommand = null
        notificationManager.dismiss(NotificationId.FAILED_UPDATE_PROFILE)
        notificationManager.post(NotificationId.PROFILE_SET_OK, TextRef.AndroidRes(app.aaps.core.ui.R.string.profile_set_ok))
        disableSuspendAlerts()
        // Delivery is running again, so end the suspension record.
        syncStoppedDelivery()
    }

    override fun isThisProfileSet(profile: PumpProfile): Boolean {
        // The activation wizard programs basal before it marks activation complete.
        if (podStateManager.activationProgress != ActivationProgress.COMPLETED || podStateManager.ltk == null) return true
        // A faulted or deactivated pod cannot accept a profile. Avoid keep-alive retries.
        if (podStateManager.isPodKaput) return true
        if (podStateManager.deliverySuspended) return false
        return mapProfileToBasalProgram(profile, PumpType.OMNIPOD_5) == podStateManager.basalProgram
    }

    // -- StateFlow status surface -------------------------------------------------------------

    private val _lastDataTime = MutableStateFlow(0L)
    override val lastDataTime: StateFlow<Long> = _lastDataTime

    private val _lastBolusTime = MutableStateFlow<Long?>(null)
    override val lastBolusTime: StateFlow<Long?> = _lastBolusTime

    private val _lastBolusAmount = MutableStateFlow<PumpInsulin?>(null)
    override val lastBolusAmount: StateFlow<PumpInsulin?> = _lastBolusAmount

    override val baseBasalRate: PumpRate
        get() {
            val rate = if (podStateManager.alarmType != null) 0.0
            else podStateManager.basalProgram?.rateAt(System.currentTimeMillis()) ?: 0.0
            return PumpRate(rate)
        }

    private val _reservoirLevel = MutableStateFlow(PumpInsulin(0.0))
    override val reservoirLevel: StateFlow<PumpInsulin> = _reservoirLevel

    // Omnipod 5 doesn't report its battery level (same finding as Dash)
    override val batteryLevel: StateFlow<Int?> = MutableStateFlow(null)

    private fun sendCommand(command: Command, responseType: KClass<out Response>): Observable<PodEvent> =
        bleManager.sendCommand(command, responseType).doOnNext { event ->
            // The BLE manager has already applied the status carried by the reply.
            if (event is PodEvent.ResponseReceived) syncPumpFlows()
        }

    private fun syncPumpFlows() {
        // lastUserBolus*, not lastBolus*: these two flows feed the Nightscout device status
        // ("LastBolus"/"LastBolusAmount"), and a drift correction is not a bolus the user gave.
        _lastBolusTime.value = podStateManager.lastUserBolusStartTime
        _lastBolusAmount.value = podStateManager.lastUserBolusRequestedUnits?.let { PumpInsulin(it) }
        _reservoirLevel.value = PumpInsulin(
            podStateManager.reservoirPulsesRemaining?.let { it * PodConstants.POD_PULSE_BOLUS_UNITS }
                ?: RESERVOIR_OVER_50_UNITS_DEFAULT
        )
        _lastDataTime.value = podStateManager.lastStatusResponseReceived ?: 0L
    }

    // -- bolus ----------------------------------------------------------------------------

    override suspend fun deliverTreatment(detailedBolusInfo: DetailedBolusInfo): PumpEnactResult = commandMutex.withLock {
        deliverBolus(detailedBolusInfo)
    }

    private suspend fun deliverBolus(detailedBolusInfo: DetailedBolusInfo): PumpEnactResult {
        require(detailedBolusInfo.carbs == 0.0) { detailedBolusInfo.toString() }
        require(detailedBolusInfo.insulin > 0) { detailedBolusInfo.toString() }

        val requestedUnits = Round.floorTo(detailedBolusInfo.insulin, PodConstants.POD_PULSE_BOLUS_UNITS)
        if (requestedUnits <= 0.0) {
            return pumpEnactResultProvider().success(false).enacted(false).bolusDelivered(0.0)
                .comment(rh.gs(R.string.omnipod_5_error_bolus_too_small))
        }

        if (!pendingDoseResolved()) {
            return pumpEnactResultProvider().success(false).enacted(false).bolusDelivered(0.0)
                .comment(rh.gs(R.string.omnipod_5_error_unresolved_dose_pending))
        }
        try {
            bolusDeliveryInProgress = true
            // Refresh the reservoir from current pod state before the gate below, same staleness
            // guard Dash uses: right after activation _reservoirLevel is otherwise still its 0.0
            // init until the next status poll.
            syncPumpFlows()
            if (requestedUnits > reservoirLevel.value.cU) {
                return pumpEnactResultProvider().success(false).enacted(false).bolusDelivered(0.0)
                    .comment(rh.gs(R.string.omnipod_5_error_not_enough_insulin))
            }
            if (podStateManager.deliveryStatus?.bolusDeliveringActive() == true) {
                return pumpEnactResultProvider().success(false).enacted(false).bolusDelivered(0.0)
                    .comment(rh.gs(R.string.omnipod_5_error_bolus_already_in_progress))
            }

            try {
                avoidSequenceClash()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                aapsLogger.warn(LTag.PUMP, "O5 bolus was withheld because the programming sequence could not be refreshed", e)
                return pumpEnactResultProvider().success(false).enacted(false).bolusDelivered(0.0)
                    .comment(rh.gs(app.aaps.core.ui.R.string.pump_unreachable))
            }
            val bolusBeepsKey = if (detailedBolusInfo.bolusType == BS.Type.SMB) OmnipodBooleanPreferenceKey.SmbBeepsEnabled
            else OmnipodBooleanPreferenceKey.BolusBeepsEnabled
            val bolusBeeps = preferences.get(bolusBeepsKey)
            val startedAt = System.currentTimeMillis()

            val pendingDose = O5PodStateManager.PendingDoseCommand(
                type = O5PodStateManager.PendingDoseType.BOLUS,
                requestedUnits = requestedUnits,
                bolusType = detailedBolusInfo.bolusType,
                startedAt = startedAt,
                sequenceNumber = podStateManager.msgSequenceNumber.toShort()
            )
            podStateManager.pendingDoseCommand = pendingDose
            podStateManager.lastBolusIsBasalCorrection = false

            val cmd = ProgramBolusCommand.Builder()
                .setUniqueId(requirePodId())
                .setSequenceNumber(podStateManager.msgSequenceNumber.toShort())
                .setNonce(FIXED_NONCE)
                .setNumberOfUnits(requestedUnits)
                .setDelayBetweenPulsesInEighthSeconds(BOLUS_DELAY_BETWEEN_PULSES_EIGHTH_SECONDS)
                .setProgramReminder(ProgramReminder(atStart = bolusBeeps, atEnd = bolusBeeps, atInterval = 0))
                // AAPS doesn't distinguish meal vs. correction insulin by the time a bolus
                // reaches the pump driver (deliverTreatment requires carbs == 0 above), so the
                // whole requested amount is reported as "correction" - matches this codebase's
                // own accurate characterization better than "meal" would, since every bolus
                // here comes from AAPS's own dosing algorithm, not a user-entered meal amount.
                .setO5BolusInfo(mealUnits = 0.0, correctionUnits = requestedUnits)
                .build()

            // Tracks whether the pod may already have the command. If it does, the pending
            // marker must survive an error so reconcilePendingDose() can settle it; if it does
            // not, clearing the marker avoids reporting a dose that was never sent.
            var commandMayHaveBeenSent = false
            val ret = try {
                sendCommand(cmd, DefaultStatusResponse::class)
                    .filter { it.isCommandSent() }
                    .doOnNext {
                        commandMayHaveBeenSent = true
                        markBolusRecordExpected(startedAt)
                    }
                    .concatMapCompletable {
                        rxCompletable(Dispatchers.IO) {
                            pumpSync.syncBolusWithPumpId(
                                timestamp = startedAt,
                                amount = PumpInsulin(requestedUnits),
                                type = detailedBolusInfo.bolusType,
                                pumpId = startedAt,
                                pumpType = PumpType.OMNIPOD_5,
                                pumpSerial = serialNumber()
                            )
                        }
                    }
                    .blockingAwait()
                // Armed only once the command is away - before that there is nothing pending
                // for the tick to reconcile.
                armStatusChecker()
                val deliveredUnits = waitForBolusDeliveryToComplete(requestedUnits).blockingGet().deliveredUnits
                if (deliveredUnits != null) {
                    finalizeBolus(pendingDose, deliveredUnits)
                    pumpEnactResultProvider().success(true).enacted(true).bolusDelivered(deliveredUnits)
                } else {
                    uncertainBolusResult()
                }
            } catch (throwable: Throwable) {
                if (throwable is CancellationException) throw throwable
                aapsLogger.error(LTag.PUMP, "O5 deliverTreatment error: $throwable")
                if (!commandMayHaveBeenSent) {
                    podStateManager.pendingDoseCommand = null
                } else {
                    if (bolusCanceled) stopBolusWithLostReply(pendingDose)
                    else if (readStatusForRecovery()) reconcilePendingDose()
                    if (podStateManager.pendingDoseCommand != null) armStatusChecker()
                }
                val delivered = podStateManager.lastBolusDeliveredUnits
                    ?.takeIf { podStateManager.lastBolusStartTime == pendingDose.startedAt && podStateManager.pendingDoseCommand == null }
                if (delivered != null) pumpEnactResultProvider().success(true).enacted(true).bolusDelivered(delivered)
                else if (podStateManager.pendingDoseCommand?.startedAt == pendingDose.startedAt) uncertainBolusResult()
                else pumpEnactResultProvider().success(bolusCanceled).enacted(false)
            }

            if (detailedBolusInfo.bolusType == BS.Type.SMB && podStateManager.pendingDoseCommand != null) {
                notifyUncertain(NotificationId.OMNIPOD_UNCERTAIN_SMB, rh.gs(R.string.omnipod_5_error_uncertain_smb, requestedUnits))
            } else if (podStateManager.pendingDoseCommand != null) {
                notifyUncertain(NotificationId.OMNIPOD_POD_FAULT, rh.gs(R.string.omnipod_5_error_bolus_delivery_status_uncertain))
            }
            return ret
        } finally {
            bolusCanceled = false
            bolusDeliveryInProgress = false
        }
    }

    private data class BolusCompletion(val deliveredUnits: Double?)

    private fun uncertainBolusResult(): PumpEnactResult =
        pumpEnactResultProvider().success(false).enacted(false)
            .comment(rh.gs(R.string.omnipod_5_error_bolus_delivery_status_uncertain))

    private suspend fun stopBolusWithLostReply(pending: O5PodStateManager.PendingDoseCommand) {
        // Read first, because a stop replaces the sequence that identifies the bolus.
        if (readStatusForRecovery()) reconcilePendingDose()
        repeat(BOLUS_RETRIES) { attempt ->
            if (podStateManager.pendingDoseCommand?.startedAt != pending.startedAt || podStateManager.isPodKaput) return
            if (attempt > 0) delay(BOLUS_RETRY_INTERVAL_MS)
            val gotStatus = try {
                cancelBolus(requireResponse = true).blockingAwait()
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                aapsLogger.warn(LTag.PUMP, "O5 bolus stop reply was lost", e)
                readStatusForRecovery()
            }
            if (gotStatus) reconcilePendingDose()
        }
    }

    private fun waitForBolusDeliveryToComplete(requestedUnits: Double, showsProgress: Boolean = true): Single<BolusCompletion> = Single.defer {
        val estimatedSeconds = ceil(requestedUnits / PodConstants.POD_PULSE_BOLUS_UNITS).toLong() * 2 + 3
        var waited = 0L
        while (waited < estimatedSeconds && !bolusCanceled) {
            waited += 1
            Thread.sleep(1000)
            if (showsProgress) bolusProgressData.updateProgress(
                delivered = PumpInsulin(
                    Round.roundTo(
                        (waited.toFloat() / estimatedSeconds) * requestedUnits,
                        PodConstants.POD_PULSE_BOLUS_UNITS
                    )
                )
            )
        }

        repeat(BOLUS_RETRIES) {
            val cmd = if (bolusCanceled) cancelBolus() else fetchStatus()
            try {
                cmd.blockingAwait()
            } catch (e: Exception) {
                aapsLogger.debug(LTag.PUMP, "waitForBolusDeliveryToComplete errorGettingStatus=$e")
                Thread.sleep(BOLUS_RETRY_INTERVAL_MS)
                return@repeat
            }
            val bolusActive = podStateManager.deliveryStatus?.bolusDeliveringActive() == true
            if (bolusActive) {
                val remainingPulses = podStateManager.bolusPulsesRemaining
                if (remainingPulses == null) {
                    Thread.sleep(BOLUS_RETRY_INTERVAL_MS)
                    return@repeat
                }
                val remainingUnits = remainingPulses.toInt() * PodConstants.POD_PULSE_BOLUS_UNITS
                val delivered = requestedUnits - remainingUnits
                val percent = (delivered / requestedUnits) * 100
                if (showsProgress) bolusProgressData.updateProgress(percent.toInt())
                val sleepSeconds = if (bolusCanceled) BOLUS_RETRY_INTERVAL_MS / 1000
                else ceil(remainingUnits / PodConstants.POD_PULSE_BOLUS_UNITS).toLong() * 2 + 3
                Thread.sleep(sleepSeconds * 1000)
            } else {
                // Only report a delivered amount when the pod actually told us how many pulses
                // are left. Without that number we cannot say what was given, so report nothing
                // and let reconcilePendingDose() settle it on the next status read - the caller
                // no longer has to guess from a bare Double.
                val remainingPulses = podStateManager.bolusPulsesRemaining
                if (remainingPulses != null) {
                    val deliveredUnits = requestedUnits - remainingPulses.toInt() * PodConstants.POD_PULSE_BOLUS_UNITS
                    return@defer Single.just(BolusCompletion(deliveredUnits))
                }
            }
        }
        Single.just(BolusCompletion(null)) // still uncertain - left for reconcilePendingDose()
    }

    /**
     * Records that a bolus treatment has been written to pumpSync for the dose started at
     * [startedAt]. If reconciliation later finds the pod never received the command, that record
     * has to be cancelled out with a zero-amount one - and this flag is how we know a record
     * exists to cancel.
     */
    private fun markBolusRecordExpected(startedAt: Long) {
        val pending = podStateManager.pendingDoseCommand ?: return
        if (pending.type == O5PodStateManager.PendingDoseType.BOLUS && pending.startedAt == startedAt) {
            podStateManager.pendingDoseCommand = pending.copy(bolusRecordExpected = true)
        }
    }

    /**
     * Writes the final delivered amount for [pending] and clears it.
     *
     * One place does this for both paths - the normal end of [deliverTreatment] and the recovery
     * in [reconcilePendingDose] - so a dose cannot be counted twice or with two different amounts.
     * The amount is clamped to what was requested, since a pulse count read back mid-delivery can
     * otherwise produce a figure above it.
     */
    private suspend fun finalizeBolus(pending: O5PodStateManager.PendingDoseCommand, deliveredUnits: Double) {
        val finalUnits = deliveredUnits.coerceIn(0.0, pending.requestedUnits ?: deliveredUnits)
        pumpSync.syncBolusWithPumpId(
            timestamp = pending.startedAt,
            amount = PumpInsulin(finalUnits),
            type = pending.bolusType ?: BS.Type.NORMAL,
            pumpId = pending.startedAt,
            pumpType = PumpType.OMNIPOD_5,
            pumpSerial = serialNumber()
        )
        // Basal-correction boluses count toward delivered *basal* insulin, not bolus insulin -
        // see O5PodStateManager.cumulativeBolusPulsesDelivered's doc comment.
        val deliveredPulses = if (pending.isBasalCorrection) {
            null
        } else {
            Math.round(finalUnits / PodConstants.POD_PULSE_BOLUS_UNITS).toShort()
        }
        podStateManager.completeBolus(
            startedAt = pending.startedAt,
            requestedUnits = pending.requestedUnits ?: finalUnits,
            deliveredUnits = finalUnits,
            deliveredPulses = deliveredPulses
        )
    }

    /**
     * Stops a bolus that is still running.
     *
     * Internal (rather than private) to allow unit testing within this module.
     */
    internal fun cancelBolus(requireResponse: Boolean = false): Completable = ensureConnected().andThen(Completable.defer {
        // StopDeliveryCommand defaults its beep to LONG_SINGLE_BEEP, so cancelling a bolus beeped
        // even with bolus beeps switched off. Honour the preference, the same way
        // cancelActiveTempBasal() does for the temp-basal stop and the way Dash gates its own
        // stop-bolus beep. Like Dash, this reads the bolus setting even for an SMB: the SMB
        // setting covers delivering one, and a cancel is a user-visible event either way.
        val bolusBeep = if (preferences.get(OmnipodBooleanPreferenceKey.BolusBeepsEnabled)) {
            BeepType.LONG_SINGLE_BEEP
        } else {
            BeepType.SILENT
        }
        val sequence = podStateManager.msgSequenceNumber.toShort()
        val cmd = StopDeliveryCommand.Builder()
            .setUniqueId(requirePodId())
            .setSequenceNumber(sequence)
            .setNonce(FIXED_NONCE)
            .setDeliveryType(StopDeliveryCommand.DeliveryType.BOLUS)
            .setBeepType(bolusBeep)
            .build()
        podStateManager.pendingDoseCommand?.takeIf { it.type == O5PodStateManager.PendingDoseType.BOLUS }?.let { pending ->
            podStateManager.pendingDoseCommand = pending.copy(bolusStopSequences = pending.bolusStopSequences.orEmpty() + sequence)
        }
        val events = sendCommand(cmd, DefaultStatusResponse::class)
        if (requireResponse) requireDefaultStatus(events) else events.ignoreElements()
    })

    override fun stopBolusDelivering() {
        aapsLogger.info(LTag.PUMP, "O5 stopBolusDelivering called")
        if (bolusDeliveryInProgress) {
            bolusCanceled = true
        }
    }

    // -- temp basal -------------------------------------------------------------------------

    override suspend fun setTempBasalAbsolute(
        absoluteRate: Double,
        durationInMinutes: Int,
        enforceNew: Boolean,
        tbrType: PumpSync.TemporaryBasalType
    ): PumpEnactResult = commandMutex.withLock {
        programTempBasal(absoluteRate, durationInMinutes, enforceNew, tbrType)
    }

    private suspend fun programTempBasal(
        absoluteRate: Double,
        durationInMinutes: Int,
        enforceNew: Boolean,
        tbrType: PumpSync.TemporaryBasalType
    ): PumpEnactResult {
        aapsLogger.info(LTag.PUMP, "O5 setTempBasalAbsolute: rate=$absoluteRate U/h duration=$durationInMinutes min enforce=$enforceNew type=$tbrType")
        if (!pendingDoseResolved()) return unresolvedDoseResult()
        return try {
            require(absoluteRate.isFinite() && absoluteRate >= 0.0)
            val podRate = Round.floorTo(absoluteRate, PodConstants.POD_PULSE_BOLUS_UNITS)
            if (podStateManager.deliveryStatus?.tempBasalActive() == true) {
                cancelActiveTempBasal()
            }
            avoidSequenceClash()
            val tempBasalBeeps = preferences.get(OmnipodBooleanPreferenceKey.TbrBeepsEnabled)
            val startedAt = System.currentTimeMillis()
            val pending = O5PodStateManager.PendingDoseCommand(
                type = O5PodStateManager.PendingDoseType.TEMP_BASAL_START,
                requestedRate = podRate,
                requestedDurationMinutes = durationInMinutes.toShort(),
                startedAt = startedAt,
                sequenceNumber = podStateManager.msgSequenceNumber.toShort(),
                tempBasalType = tbrType
            )
            val cmd = ProgramTempBasalCommand.Builder()
                .setUniqueId(requirePodId())
                .setSequenceNumber(podStateManager.msgSequenceNumber.toShort())
                .setNonce(FIXED_NONCE)
                .setProgramReminder(ProgramReminder(atStart = tempBasalBeeps, atEnd = tempBasalBeeps, atInterval = 0))
                .setRateInUnitsPerHour(podRate)
                .setDurationInMinutes(durationInMinutes.toShort())
                .build()
            podStateManager.pendingDoseCommand = pending
            armStatusChecker()
            var mayHaveReachedPod = false
            val receivedStartReply = try {
                requireDefaultStatus(sendCommand(cmd, DefaultStatusResponse::class).doOnNext { event ->
                    if (event.isCommandSent() || event is PodEvent.ResponseReceived) mayHaveReachedPod = true
                }).blockingAwait()
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!mayHaveReachedPod) {
                    podStateManager.pendingDoseCommand = null
                    throw e
                }
                if (!readStatusForRecovery()) throw e
                reconcilePendingDose()
                if (podStateManager.pendingDoseCommand != null) throw e
                if (podStateManager.deliveryStatus?.tempBasalActive() != true) {
                    return pumpEnactResultProvider().success(false).enacted(false)
                }
                false
            }

            if (receivedStartReply) recordTempBasal(pending, podRate, durationInMinutes.toShort())
            if (needsBasalCorrection()) deliverBasalCorrection()
            pumpEnactResultProvider().success(true).enacted(true).isPercent(false).absolute(podRate).duration(durationInMinutes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            aapsLogger.error(LTag.PUMP, "Error in O5 setTempBasalAbsolute", e)
            notifyUncertain(NotificationId.OMNIPOD_TBR_ALERTS, rh.gs(R.string.omnipod_5_error_setting_temp_basal_might_have_failed))
            pumpEnactResultProvider().success(false).enacted(false)
        }
    }

    private suspend fun recordTempBasal(pending: O5PodStateManager.PendingDoseCommand, rate: Double, durationMinutes: Short) {
        val duration = T.mins(durationMinutes.toLong()).msecs()
        pumpSync.syncTemporaryBasalWithPumpId(
            timestamp = pending.startedAt,
            rate = PumpRate(rate),
            duration = duration,
            isAbsolute = true,
            type = pending.tempBasalType ?: PumpSync.TemporaryBasalType.NORMAL,
            pumpId = pending.startedAt,
            pumpType = PumpType.OMNIPOD_5,
            pumpSerial = serialNumber()
        )
        val stillWithinDuration = pending.startedAt + duration > System.currentTimeMillis()
        podStateManager.activeTempBasalStartTime = pending.startedAt.takeIf { stillWithinDuration }
        podStateManager.activeTempBasalRate = rate.takeIf { stillWithinDuration }
        podStateManager.activeTempBasalDurationMinutes = durationMinutes.takeIf { stillWithinDuration }
        podStateManager.pendingDoseCommand = null
    }

    override suspend fun setTempBasalPercent(percent: Int, durationInMinutes: Int, enforceNew: Boolean, tbrType: PumpSync.TemporaryBasalType): PumpEnactResult =
        error("Pump doesn't support percent basal rate")

    override suspend fun cancelTempBasal(enforceNew: Boolean): PumpEnactResult = commandMutex.withLock {
        cancelTempBasalLocked()
    }

    private suspend fun cancelTempBasalLocked(): PumpEnactResult {
        if (podStateManager.deliveryStatus?.tempBasalActive() != true && pumpSync.expectedPumpState().temporaryBasal == null) {
            return pumpEnactResultProvider().success(true).enacted(false)
        }
        if (!pendingDoseResolved()) return unresolvedDoseResult()
        return try {
            cancelActiveTempBasal()
            pumpEnactResultProvider().success(true).enacted(true)
        } catch (e: Exception) {
            aapsLogger.error(LTag.PUMP, "Error in O5 cancelTempBasal", e)
            notifyUncertain(NotificationId.OMNIPOD_TBR_ALERTS, rh.gs(R.string.omnipod_5_error_cancel_temp_basal_result_is_uncertain))
            pumpEnactResultProvider().success(false).enacted(false)
        }
    }

    private suspend fun cancelActiveTempBasal() {
        avoidSequenceClash()
        podStateManager.pendingDoseCommand = O5PodStateManager.PendingDoseCommand(
            type = O5PodStateManager.PendingDoseType.TEMP_BASAL_CANCEL,
            startedAt = System.currentTimeMillis(),
            sequenceNumber = podStateManager.msgSequenceNumber.toShort()
        )
        armStatusChecker()
        // StopDeliveryCommand defaults its beep to LONG_SINGLE_BEEP, and the loop stops the temp
        // basal before setting a new one on most cycles - so the pod beeped once every cycle,
        // regardless of the confirmation-beep settings (those gate the ProgramReminder on the new
        // delivery, not the beep on this stop). Honour the TBR-beep preference here, the way Dash
        // gates its own stop/suspend beep: silent unless the user asked for a beep.
        val tbrBeep = if (preferences.get(OmnipodBooleanPreferenceKey.TbrBeepsEnabled)) BeepType.LONG_SINGLE_BEEP else BeepType.SILENT
        val cmd = StopDeliveryCommand.Builder()
            .setUniqueId(requirePodId())
            .setSequenceNumber(podStateManager.msgSequenceNumber.toShort())
            .setNonce(FIXED_NONCE)
            .setDeliveryType(StopDeliveryCommand.DeliveryType.TEMP_BASAL)
            .setBeepType(tbrBeep)
            .build()
        try {
            sendCommand(cmd, DefaultStatusResponse::class).ignoreElements().blockingAwait()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!readStatusForRecovery()) throw e
            val status = podStateManager.deliveryStatus
            if (status == null || (!status.basalActive() && !status.suspended())) throw e
        }
        podStateManager.activeTempBasalStartTime = null
        podStateManager.activeTempBasalRate = null
        podStateManager.activeTempBasalDurationMinutes = null
        podStateManager.pendingDoseCommand = null
        if (needsBasalCorrection()) deliverBasalCorrection()
    }

    override suspend fun setExtendedBolus(insulin: Double, durationInMinutes: Int): PumpEnactResult =
        pumpEnactResultProvider().success(false).enacted(false)
            .comment(rh.gs(R.string.omnipod_5_error_extended_bolus_not_supported))

    override suspend fun cancelExtendedBolus(): PumpEnactResult =
        pumpEnactResultProvider().success(false).enacted(false)
            .comment(rh.gs(R.string.omnipod_5_error_extended_bolus_not_supported))

    // -- misc ---------------------------------------------------------------------------------

    override val pumpDescription: PumpDescription = Companion.pumpDescription
    override fun manufacturer(): ManufacturerType = ManufacturerType.Insulet
    override fun model(): PumpType = pumpDescription.pumpType
    override fun serialNumber(): String = podStateManager.podId?.toString() ?: "O5-unpaired"
    override val isFakingTempsByExtendedBoluses: Boolean = false

    override suspend fun loadTDDs(): PumpEnactResult =
        pumpEnactResultProvider().success(false).enacted(false)
            .comment(rh.gs(R.string.omnipod_5_error_tdd_not_supported))

    override fun canHandleDST(): Boolean = false

    override fun executeCustomCommand(customCommand: CustomCommand): PumpEnactResult = runBlocking {
        commandMutex.withLock { executeCustomCommandLocked(customCommand) }
    }

    private suspend fun executeCustomCommandLocked(customCommand: CustomCommand): PumpEnactResult =
        when (customCommand) {
            is CommandPairNewPod      -> if (podStateManager.pendingDoseCommand == null) pairNewPod() else unresolvedDoseResult()
            is CommandDeactivatePod   -> deactivatePod()
            is CommandSilenceAlerts   -> if (pendingDoseResolved()) silenceAlerts() else unresolvedDoseResult()
            is CommandResumeDelivery  -> resumeOrHandleTimeChange()
            is CommandSuspendDelivery -> if (pendingDoseResolved()) suspendDelivery() else unresolvedDoseResult()
            is CommandPlayTestBeep    -> if (pendingDoseResolved()) playTestBeep() else unresolvedDoseResult()
            is CommandHandleTimeChange -> resumeOrHandleTimeChange()
            is CommandUpdateAlertConfiguration -> updateAlertConfiguration()
            is CommandDisableSuspendAlerts     -> disableSuspendAlerts()
            is CommandDeliverBasalCorrection   -> deliverBasalCorrection()
            else                      -> {
                aapsLogger.warn(LTag.PUMP, "Unsupported custom command: " + customCommand.javaClass.name)
                pumpEnactResultProvider().success(false).enacted(false).comment(
                    rh.gs(R.string.omnipod_common_error_unsupported_custom_command, customCommand.javaClass.name)
                )
            }
        }

    private fun pairNewPod(): PumpEnactResult =
        try {
            bleManager.pairNewPod().ignoreElements().blockingAwait()
            pumpEnactResultProvider().success(true).enacted(true)
        } catch (e: Exception) {
            aapsLogger.error(LTag.PUMP, "Error pairing new O5 pod", e)
            pumpEnactResultProvider().success(false).enacted(false)
        }

    private fun deactivatePod(): PumpEnactResult =
        try {
            val cmd = DeactivateCommand.Builder()
                .setUniqueId(requirePodId())
                .setSequenceNumber(podStateManager.msgSequenceNumber.toShort())
                .setNonce(FIXED_NONCE)
                .build()
            val statusBeforeCommand = podStateManager.podStatus
            try {
                sendCommand(cmd, DefaultStatusResponse::class)
                    .filter { event ->
                        event is PodEvent.ResponseReceived &&
                            (event.response is DefaultStatusResponse || (event.response as? AlarmStatusResponse)?.podStatus == PodStatus.DEACTIVATED)
                    }
                    .switchIfEmpty(Observable.error(MessageIOException("No Omnipod 5 deactivation reply")))
                    .ignoreElements()
                    .blockingAwait()
            } catch (e: Exception) {
                // blockingAwait wraps checked read errors in a RuntimeException.
                if (e !is MessageIOException && e.cause !is MessageIOException) throw e
                // The BLE manager records an alarm reply before reporting the read error.
                // Only a new transition to DEACTIVATED confirms this command.
                if (statusBeforeCommand == PodStatus.DEACTIVATED || podStateManager.podStatus != PodStatus.DEACTIVATED) throw e
                aapsLogger.info(LTag.PUMP, "O5 alarm reply confirmed pod deactivation")
            }
            removePod()
            pumpEnactResultProvider().success(true).enacted(true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            aapsLogger.error(LTag.PUMP, "Error deactivating O5 pod", e)
            pumpEnactResultProvider().success(false).enacted(false)
        }

    internal fun discardPod() = runBlocking {
        commandMutex.withLock { removePod() }
    }

    private fun removePod() {
        // The Bluetooth address is needed to remove the bond and is cleared by reset().
        bleManager.removeBond()
        podStateManager.reset()
        _reservoirLevel.value = PumpInsulin(0.0)
        _lastDataTime.value = 0L
        _lastBolusTime.value = null
        _lastBolusAmount.value = null
        notificationManager.dismiss(NotificationId.OMNIPOD_POD_FAULT)
    }

    private fun silenceAlerts(): PumpEnactResult =
        podStateManager.activeAlerts?.let { alerts ->
            try {
                val cmd = SilenceAlertsCommand.Builder()
                    .setUniqueId(requirePodId())
                    .setSequenceNumber(podStateManager.msgSequenceNumber.toShort())
                    .setNonce(FIXED_NONCE)
                    .setAlertTypes(alerts)
                    .build()
                sendCommand(cmd, DefaultStatusResponse::class).ignoreElements().blockingAwait()
                pumpEnactResultProvider().success(true).enacted(true)
            } catch (e: Exception) {
                aapsLogger.error(LTag.PUMP, "Error silencing O5 alerts", e)
                pumpEnactResultProvider().success(false).enacted(false)
            }
        } ?: pumpEnactResultProvider().success(false).enacted(false).comment(rh.gs(R.string.omnipod_5_error_no_active_alerts))

    private suspend fun suspendDelivery(): PumpEnactResult =
        try {
            sendSuspendDelivery()
            pumpEnactResultProvider().success(true).enacted(true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            aapsLogger.error(LTag.PUMP, "Error suspending O5 delivery", e)
            pumpEnactResultProvider().success(false).enacted(false)
        }

    private suspend fun sendSuspendDelivery(beepType: BeepType? = null) {
        avoidSequenceClash()
        val sequence = podStateManager.msgSequenceNumber.toShort()
        val command = SuspendDeliveryCommand.Builder()
            .setUniqueId(requirePodId())
            .setSequenceNumber(sequence)
            .setNonce(FIXED_NONCE)
            .apply { beepType?.let { setBeepType(it) } }
            .build()
        val pending = O5PodStateManager.PendingDoseCommand(
            type = O5PodStateManager.PendingDoseType.SUSPEND,
            startedAt = System.currentTimeMillis(),
            sequenceNumber = sequence
        )
        podStateManager.pendingDoseCommand = pending
        armStatusChecker()
        requireDefaultStatus(sendCommand(command, DefaultStatusResponse::class)).blockingAwait()
        check(podStateManager.deliveryStatus?.suspended() == true) { "Omnipod 5 did not confirm suspension" }
        confirmSuspension(pending)
    }

    private suspend fun confirmSuspension(pending: O5PodStateManager.PendingDoseCommand) {
        podStateManager.deliverySuspended = true
        podStateManager.suspendAlertsEnabled = true
        syncStoppedDelivery(stoppedAt = pending.startedAt)
        podStateManager.pendingDoseCommand = null
    }

    private fun playTestBeep(): PumpEnactResult =
        try {
            val silentReminder = ProgramReminder(atStart = false, atEnd = false, atInterval = 0)
            val cmd = ProgramBeepsCommand.Builder()
                .setUniqueId(requirePodId())
                .setSequenceNumber(podStateManager.msgSequenceNumber.toShort())
                .setImmediateBeepType(BeepType.LONG_SINGLE_BEEP)
                .setBasalReminder(silentReminder)
                .setTempBasalReminder(silentReminder)
                .setBolusReminder(silentReminder)
                .build()
            sendCommand(cmd, DefaultStatusResponse::class).ignoreElements().blockingAwait()
            pumpEnactResultProvider().success(true).enacted(true)
        } catch (e: Exception) {
            aapsLogger.error(LTag.PUMP, "Error playing O5 test beep", e)
            pumpEnactResultProvider().success(false).enacted(false)
        }

    /** Resume Delivery and Handle Time Change are both just "(re)program the current
     *  basal profile" - [ProgramBasalCommand] always sets the pod's current time and
     *  implicitly resumes delivery, same as Dash's identical handling of both. */
    private suspend fun resumeOrHandleTimeChange(): PumpEnactResult =
        pumpSync.expectedPumpState().profile?.let { programBasalProfile(it) }
            ?: pumpEnactResultProvider().success(false).enacted(false).comment(rh.gs(R.string.omnipod_5_error_no_active_profile))

    private fun notifyUncertain(id: NotificationId, message: String) {
        if (podStateManager.pendingDoseCommand != null) {
            notificationManager.post(id, message, sound = AlarmSound.BOLUS_ERROR)
        }
    }

    // -- alert config sync -----------------------------------------------------------------

    /** Re-pushes expiration/low-reservoir alert config to the pod when preferences have
     *  changed since the last successful push - safe to call often (see [getPumpStatus]'s
     *  call site), since it's a no-op whenever nothing has changed. Mirrors Dash's
     *  updateAlertConfiguration(), minus its isPodRunning/expiry-negative guards (O5's
     *  activationProgress check below covers the same intent). */
    private fun updateAlertConfiguration(): PumpEnactResult {
        if (podStateManager.pendingDoseCommand != null) return unresolvedDoseResult()
        val expirationReminderEnabled = preferences.get(OmnipodBooleanPreferenceKey.ExpirationReminder)
        val expirationReminderHours = preferences.get(OmnipodIntPreferenceKey.ExpirationReminderHours)
        val expirationAlarmEnabled = preferences.get(OmnipodBooleanPreferenceKey.ExpirationAlarm)
        val expirationAlarmHours = preferences.get(OmnipodIntPreferenceKey.ExpirationAlarmHours)
        val lowReservoirAlertEnabled = preferences.get(OmnipodBooleanPreferenceKey.LowReservoirAlert)
        val lowReservoirAlertUnits = preferences.get(OmnipodIntPreferenceKey.LowReservoirAlertUnits)
        val current = O5PodStateManager.SyncedAlertSettings(
            expirationReminderEnabled, expirationReminderHours,
            expirationAlarmEnabled, expirationAlarmHours,
            lowReservoirAlertEnabled, lowReservoirAlertUnits
        )

        if (podStateManager.syncedAlertSettings == current) {
            return pumpEnactResultProvider().success(true).enacted(false)
        }
        if (podStateManager.activationProgress != ActivationProgress.COMPLETED) {
            // Nothing paired/running to push to yet - the wizard programs the initial
            // config itself during activation (see buildO5ExpirationAlerts's call site).
            return pumpEnactResultProvider().success(true).enacted(false)
        }

        return try {
            val alerts = buildO5ExpirationAlerts(podStateManager, preferences, aapsLogger) + AlertConfiguration(
                AlertType.LOW_RESERVOIR,
                enabled = lowReservoirAlertEnabled,
                durationInMinutes = 0,
                autoOff = false,
                AlertTrigger.ReservoirVolumeTrigger((lowReservoirAlertUnits * 10).toShort()),
                BeepType.FOUR_TIMES_BIP_BEEP,
                BeepRepetitionType.XXX
            )
            val cmd = ProgramAlertsCommand.Builder()
                .setUniqueId(requirePodId())
                .setSequenceNumber(podStateManager.msgSequenceNumber.toShort())
                .setNonce(FIXED_NONCE)
                .setAlertConfigurations(alerts)
                .build()
            sendCommand(cmd, DefaultStatusResponse::class).ignoreElements().blockingAwait()
            podStateManager.syncedAlertSettings = current
            pumpEnactResultProvider().success(true).enacted(true)
        } catch (e: Exception) {
            aapsLogger.error(LTag.PUMP, "Error updating O5 alert configuration", e)
            pumpEnactResultProvider().success(false).enacted(false)
        }
    }

    /** Silences the pod's SUSPEND_ENDED alert once delivery has resumed - see
     *  [podStateManager]'s suspendAlertsEnabled doc comment.
     *
     *  Always sends the disable command (no early return on the tracking flag), the same
     *  as Dash's disableSuspendAlerts(). The flag is only used to decide whether to clear
     *  it afterwards. Gating the send on the flag left the SUSPEND_ENDED alert armed after
     *  a basal profile change, so the pod kept beeping "insulin delivery is suspended". */
    private fun disableSuspendAlerts(): PumpEnactResult {
        if (podStateManager.pendingDoseCommand != null) return unresolvedDoseResult()
        return try {
            val cmd = ProgramAlertsCommand.Builder()
                .setUniqueId(requirePodId())
                .setSequenceNumber(podStateManager.msgSequenceNumber.toShort())
                .setNonce(FIXED_NONCE)
                .setAlertConfigurations(
                    listOf(
                        AlertConfiguration(
                            AlertType.SUSPEND_ENDED, enabled = false, durationInMinutes = 0, autoOff = false,
                            AlertTrigger.TimerTrigger(0), BeepType.FOUR_TIMES_BIP_BEEP, BeepRepetitionType.EVERY_MINUTE_AND_EVERY_15_MIN
                        )
                    )
                )
                .build()
            sendCommand(cmd, DefaultStatusResponse::class).ignoreElements().blockingAwait()
            podStateManager.suspendAlertsEnabled = false
            pumpEnactResultProvider().success(true).enacted(true)
        } catch (e: Exception) {
            aapsLogger.error(LTag.PUMP, "Error disabling O5 suspend alerts", e)
            pumpEnactResultProvider().success(false).enacted(false)
        }
    }

    // -- basal drift correction --------------------------------------------------------------

    /** Mirrors OmnipodDashPodStateManagerImpl.needsBasalCorrection() exactly (thresholds,
     *  cooldown, drift-reset/zero-TBR safety checks), adapted to O5's flat temp-basal
     *  fields in place of Dash's TempBasal object. Opt-in via the same
     *  [ExternalOptions.ENABLE_OMNIPOD_DRIFT_COMPENSATION] semaphore file Dash uses. */
    private fun needsBasalCorrection(): Boolean {
        if (!config.isEnabled(ExternalOptions.ENABLE_OMNIPOD_DRIFT_COMPENSATION)) return false

        val correctionThreshold = -PodConstants.POD_PULSE_BOLUS_UNITS / 2 // -0.025U

        if (podStateManager.activationProgress != ActivationProgress.COMPLETED) return false
        if (podStateManager.deliverySuspended || podStateManager.alarmType != null) return false

        podStateManager.lastBasalCorrectionTime?.let {
            if (System.currentTimeMillis() - it < 2 * 60 * 1000L) return false
        }

        val drift = podStateManager.basalDrift

        // Reset if drift exceeds boundaries (over-delivery or severe under-delivery). Thresholds
        // are intentionally tight: a reset is preferred over risking over-correction.
        if (drift >= PodConstants.POD_PULSE_BOLUS_UNITS * 2 || drift <= -PodConstants.POD_PULSE_BOLUS_UNITS * 2) {
            aapsLogger.warn(LTag.PUMP, "Resetting O5 basal drift: drift=${"%.3f".format(drift)}U")
            podStateManager.basalExpected = podStateManager.basalDelivered
            return false
        }

        if (drift > correctionThreshold) return false

        // Safety check: don't correct when TBR = 0 (algorithm explicitly requested zero insulin),
        // except a zero temp due to recent bolus delivery, where corrections are still allowed.
        // lastUserBolusStartTime, not lastBolusStartTime: a correction is itself recorded as the last
        // bolus, so without the filter every correction would refresh the 5-minute window that permits
        // the next one, leaving the 2-minute cooldown as the only limiter - 0.05U every 2 min against a
        // zero TBR, i.e. exactly when the algorithm asked for nothing.
        if (podStateManager.activeTempBasalRate == 0.0) {
            val timeSinceLastBolus = podStateManager.lastUserBolusStartTime?.let { System.currentTimeMillis() - it }
            if (timeSinceLastBolus == null || timeSinceLastBolus >= 5 * 60 * 1000L) return false
        }

        return true
    }

    /** Delivers a single POD_PULSE_BOLUS_UNITS (0.05U) correction bolus to true up basal
     *  drift - see [needsBasalCorrection]. Reuses [waitForBolusDeliveryToComplete] for the
     *  same progress-polling/confirmation logic a regular bolus uses. */
    private fun deliverBasalCorrection(): PumpEnactResult {
        if (!needsBasalCorrection()) {
            aapsLogger.info(LTag.PUMP, "O5 basal correction no longer appropriate")
            return pumpEnactResultProvider().success(true).enacted(false)
        }
        // Same stacking guard the dose entry points get, but plain refusal rather than
        // [pendingDoseResolved]'s resolve-first: this is not a suspend function, and making it
        // one would ripple out through the non-suspend executeCustomCommand path for the sake
        // of a single 0.05 U pulse. Skipping one correction is harmless - the next status poll
        // reconciles the pending dose and the correction is reconsidered from scratch.
        if (podStateManager.pendingDoseCommand != null) {
            aapsLogger.info(LTag.PUMP, "O5 basal correction skipped: an earlier dose is still unresolved")
            return pumpEnactResultProvider().success(false).enacted(false)
        }
        podStateManager.lastBasalCorrectionTime = System.currentTimeMillis()

        val requestedInsulinAmount = PodConstants.POD_PULSE_BOLUS_UNITS
        syncPumpFlows()
        if (requestedInsulinAmount > reservoirLevel.value.cU) {
            aapsLogger.info(LTag.PUMP, "O5 basal correction skipped: not enough insulin in reservoir")
            return pumpEnactResultProvider().success(false).enacted(false)
        }
        if (podStateManager.deliveryStatus?.bolusDeliveringActive() == true) {
            aapsLogger.info(LTag.PUMP, "O5 basal correction skipped: bolus already in progress")
            return pumpEnactResultProvider().success(false).enacted(false)
        }

        try {
            avoidSequenceClash()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            aapsLogger.warn(LTag.PUMP, "O5 basal correction withheld because the programming sequence could not be refreshed", e)
            return pumpEnactResultProvider().success(false).enacted(false)
        }

        var commandMayHaveBeenSent = false
        return try {
            bolusDeliveryInProgress = true
            podStateManager.basalCorrectionInProgress = true
            aapsLogger.info(LTag.PUMP, "Delivering O5 basal correction")

            val startedAt = System.currentTimeMillis()
            val pendingDose = O5PodStateManager.PendingDoseCommand(
                type = O5PodStateManager.PendingDoseType.BOLUS,
                requestedUnits = requestedInsulinAmount,
                bolusType = BS.Type.NORMAL,
                startedAt = startedAt,
                isBasalCorrection = true,
                sequenceNumber = podStateManager.msgSequenceNumber.toShort()
            )
            podStateManager.pendingDoseCommand = pendingDose
            // Tag it, so this correction cannot satisfy the zero-TBR exemption in
            // needsBasalCorrection and re-arm the 5-minute window for the next one.
            podStateManager.lastBolusIsBasalCorrection = true

            val cmd = ProgramBolusCommand.Builder()
                .setUniqueId(requirePodId())
                .setSequenceNumber(podStateManager.msgSequenceNumber.toShort())
                .setNonce(FIXED_NONCE)
                .setNumberOfUnits(requestedInsulinAmount)
                .setDelayBetweenPulsesInEighthSeconds(BOLUS_DELAY_BETWEEN_PULSES_EIGHTH_SECONDS)
                .setProgramReminder(ProgramReminder(atStart = false, atEnd = false, atInterval = 0))
                .setO5BolusInfo(mealUnits = 0.0, correctionUnits = requestedInsulinAmount)
                .build()
            sendCommand(cmd, DefaultStatusResponse::class)
                .filter { it.isCommandSent() }
                .doOnNext {
                    commandMayHaveBeenSent = true
                    markBolusRecordExpected(startedAt)
                }
                .ignoreElements()
                .blockingAwait()
            armStatusChecker()
            runBlocking {
                pumpSync.syncBolusWithPumpId(
                    timestamp = startedAt,
                    amount = PumpInsulin(requestedInsulinAmount),
                    type = BS.Type.NORMAL,
                    pumpId = startedAt,
                    pumpType = PumpType.OMNIPOD_5,
                    pumpSerial = serialNumber()
                )
            }
            val completion = waitForBolusDeliveryToComplete(requestedInsulinAmount, showsProgress = false).blockingGet()
            val deliveredUnits = completion.deliveredUnits
            if (deliveredUnits != null) {
                runBlocking { finalizeBolus(pendingDose, deliveredUnits) }
                aapsLogger.info(LTag.PUMP, "O5 basal correction delivered: $deliveredUnits U")
                pumpEnactResultProvider().success(true).enacted(true).bolusDelivered(deliveredUnits)
            } else {
                pumpEnactResultProvider().success(true).enacted(true).bolusDelivered(requestedInsulinAmount)
                    .comment(rh.gs(R.string.omnipod_5_error_bolus_delivery_status_uncertain))
            }
        } catch (e: Exception) {
            aapsLogger.error(LTag.PUMP, "O5 basal correction delivery failed", e)
            if (!commandMayHaveBeenSent) {
                podStateManager.pendingDoseCommand = null
            } else {
                armStatusChecker()
            }
            pumpEnactResultProvider().success(false).enacted(false)
        } finally {
            // A Stop requested during this correction must not carry over to the next bolus.
            bolusCanceled = false
            bolusDeliveryInProgress = false
            podStateManager.basalCorrectionInProgress = false
        }
    }

    // -- preference screen ------------------------------------------------------------------

    /**
     * Mirrors the notification settings grouping in the Dash driver.
     *
     * Without this the O5 alert and beep preferences were read at runtime but had no screen to
     * set them from, so they were stuck at their defaults.
     */
    override fun getPreferenceScreenContent() = PreferenceSubScreenDef(
        key = "omnipod_5_settings",
        titleResId = R.string.omnipod_5_name,
        items = listOf(
            PreferenceSubScreenDef(
                key = "omnipod_5_beeps",
                titleResId = R.string.omnipod_common_preferences_category_confirmation_beeps,
                items = listOf(
                    OmnipodBooleanPreferenceKey.BolusBeepsEnabled,
                    OmnipodBooleanPreferenceKey.BasalBeepsEnabled,
                    OmnipodBooleanPreferenceKey.SmbBeepsEnabled,
                    OmnipodBooleanPreferenceKey.TbrBeepsEnabled
                )
            ),
            PreferenceSubScreenDef(
                key = "omnipod_5_alerts",
                titleResId = R.string.omnipod_common_preferences_category_alerts,
                items = listOf(
                    OmnipodBooleanPreferenceKey.ExpirationReminder,
                    OmnipodIntPreferenceKey.ExpirationReminderHours,
                    OmnipodBooleanPreferenceKey.ExpirationAlarm,
                    OmnipodIntPreferenceKey.ExpirationAlarmHours,
                    OmnipodBooleanPreferenceKey.LowReservoirAlert,
                    OmnipodIntPreferenceKey.LowReservoirAlertUnits
                )
            ),
            PreferenceSubScreenDef(
                key = "omnipod_5_notifications",
                titleResId = R.string.omnipod_common_preferences_category_notifications,
                items = listOf(
                    OmnipodBooleanPreferenceKey.SoundUncertainTbrNotification,
                    OmnipodBooleanPreferenceKey.SoundUncertainSmbNotification,
                    OmnipodBooleanPreferenceKey.SoundUncertainBolusNotification,
                    DashBooleanPreferenceKey.SoundDeliverySuspendedNotification
                )
            ),
            O5IntentKey.CertificateStore.withCompose(
                ComposeScreenContent { onBack ->
                    O5CertificateStoreScreen(onBack = onBack)
                }
            )
        ),
        icon = pluginDescription.icon
    )

}
