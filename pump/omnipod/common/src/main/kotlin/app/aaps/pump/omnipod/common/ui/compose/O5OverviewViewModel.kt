package app.aaps.pump.omnipod.common.ui.compose

import app.aaps.pump.omnipod.common.bledriver.pod.definition.isFault
import app.aaps.pump.omnipod.common.ui.podFaultTextOrNull
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.interfaces.pump.PumpRate
import app.aaps.core.interfaces.pump.defs.determineCorrectBasalSize
import app.aaps.core.interfaces.pump.defs.determineCorrectBolusSize
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.queue.CustomCommand
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.pump.omnipod.common.bledriver.pod.definition.PodStatus
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.ui.compose.StatusLevel
import app.aaps.core.ui.compose.ScreenAction
import app.aaps.core.ui.compose.pump.PumpCommunicationStatus
import app.aaps.core.ui.compose.pump.PumpInfoRow
import app.aaps.core.ui.compose.pump.PumpOverviewUiState
import app.aaps.core.ui.compose.pump.tickerFlow
import app.aaps.pump.omnipod.common.O5PumpPlugin
import app.aaps.pump.omnipod.common.bledriver.pod.definition.ActivationProgress
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlertType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.PodConstants
import app.aaps.pump.omnipod.common.bledriver.pod.state.O5PodStateManager
import app.aaps.pump.omnipod.common.bledriver.pod.state.expiry
import app.aaps.pump.omnipod.common.queue.command.CommandDeactivatePod
import app.aaps.pump.omnipod.common.queue.command.CommandHandleTimeChange
import app.aaps.pump.omnipod.common.queue.command.CommandPlayTestBeep
import app.aaps.pump.omnipod.common.queue.command.CommandResumeDelivery
import app.aaps.pump.omnipod.common.queue.command.CommandSilenceAlerts
import app.aaps.pump.omnipod.common.queue.command.CommandSuspendDelivery
import app.aaps.pump.omnipod.common.ui.wizard.compose.ActivationType
import app.aaps.pump.omnipod.common.ui.wizard.compose.OmnipodOverviewEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.ZonedDateTime
import java.util.Locale
import app.aaps.core.ui.R as CoreUiR
import app.aaps.pump.omnipod.common.R as CommonR

/**
 * O5's pod-status display screen, mirroring
 * [app.aaps.pump.omnipod.dash.ui.compose.DashOverviewViewModel]'s structure. O5's
 * [O5PodStateManager] is flatter than Dash's state manager (no computed derived
 * properties, no `activeCommand`/`lastBolus`/`tempBasal` value objects, no per-retry
 * connection-quality counters, no timezone-drift tracking) - those are approximated here
 * from O5's own flat fields ([O5PodStateManager.pendingDoseCommand] in place of Dash's
 * `activeCommand`, the [expiry] extension in place of Dash's `expiry` property, etc.)
 * rather than adding matching complexity to the state manager. No pod-history feature
 * exists for O5 (no `DashHistory` equivalent), so there is no History action/screen here.
 */
@Stable
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Inject
class O5OverviewViewModel(
    private val rh: ResourceHelper,
    private val podStateManager: O5PodStateManager,
    private val commandQueue: CommandQueue,
    private val rxBus: RxBus,
    private val dateUtil: DateUtil,
    private val config: Config,
    private val ch: ConcentrationHelper,
    pump: O5PumpPlugin
) : ViewModel() {

    companion object {

        private const val PLACEHOLDER = "-"

        /** Hours the pod keeps delivering after its expiry time before it stops for good. */
        private const val POD_GRACE_PERIOD_HOURS = 8L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val communicationStatus = PumpCommunicationStatus(rxBus, commandQueue, rh, scope)

    private val _events = MutableSharedFlow<OmnipodOverviewEvent>(extraBufferCapacity = 5)
    val events: SharedFlow<OmnipodOverviewEvent> = _events

    val uiState: StateFlow<PumpOverviewUiState> = combine(
        communicationStatus.refreshTrigger,
        tickerFlow(15_000L),
        pump.lastDataTime,
        pump.reservoirLevel
    ) { _, _, _, _ -> buildUiState() }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = buildUiState()
    )

    private fun buildUiState(): PumpOverviewUiState =
        PumpOverviewUiState(
            statusBanner = communicationStatus.statusBanner(),
            infoRows = buildInfoRows(),
            primaryActions = buildPrimaryActions(),
            managementActions = buildManagementActions(),
            queueStatus = communicationStatus.queueStatus()
        )

    // region Info Rows

    private fun buildInfoRows(): List<PumpInfoRow> = buildList {
        val activated = podStateManager.activationProgress.isAtLeast(ActivationProgress.SET_UNIQUE_ID)

        add(
            PumpInfoRow(
                label = rh.gs(CommonR.string.omnipod_common_overview_bluetooth_address),
                value = podStateManager.bluetoothAddress ?: PLACEHOLDER
            )
        )
        val attempts = podStateManager.connectionAttempts
        val connQuality = if (attempts > 0) {
            val pct = podStateManager.successfulConnections.toDouble() / attempts * 100
            "${podStateManager.successfulConnections}/$attempts :: ${String.format(Locale.getDefault(), "%.2f %%", pct)}"
        } else PLACEHOLDER
        add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_bluetooth_connection_quality), value = connQuality))

        if (config.isEngineeringMode()) {
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_delivery_status), value = podStateManager.deliveryStatus?.toString() ?: PLACEHOLDER))
        }

        if (!activated) {
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_pod_unique_id), value = PLACEHOLDER))
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_lot_number), value = PLACEHOLDER))
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_pod_sequence_number), value = PLACEHOLDER))
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_firmware_version), value = PLACEHOLDER))
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_time_on_pod), value = PLACEHOLDER))
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_pod_expiry_date), value = PLACEHOLDER))
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_pod_hard_end_date), value = PLACEHOLDER))
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_pod_status), value = buildPodStatusText(), level = buildPodStatusLevel()))
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_last_connection), value = PLACEHOLDER))
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_last_bolus), value = PLACEHOLDER))
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_base_basal_rate), value = PLACEHOLDER))
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_temp_basal_rate), value = PLACEHOLDER, visible = false))
            add(PumpInfoRow(label = rh.gs(CoreUiR.string.reservoir_label), value = PLACEHOLDER))
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_total_delivered), value = PLACEHOLDER))
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_pod_active_alerts), value = PLACEHOLDER))
            add(PumpInfoRow(label = rh.gs(CoreUiR.string.errors), value = PLACEHOLDER))
        } else {
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_pod_unique_id), value = podStateManager.podId.toString()))
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_lot_number), value = podStateManager.lotNumber.toString()))
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_pod_sequence_number), value = podStateManager.podSequenceNumber.toString()))
            add(
                PumpInfoRow(
                    label = rh.gs(CommonR.string.omnipod_common_overview_firmware_version),
                    value = rh.gs(CommonR.string.omnipod_common_overview_firmware_version_value, podStateManager.firmwareVersion.toString(), podStateManager.bleVersion.toString())
                )
            )

            // Time on pod - O5 has no timezone-sync tracking (unlike Dash), so this is just
            // elapsed pod-clock time since activation, no timezone-drift warning level.
            val timeOnPodValue = podStateManager.minutesSinceActivation?.let { minutes ->
                dateUtil.dateAndTimeString(System.currentTimeMillis() - minutes * 60_000L)
            } ?: PLACEHOLDER
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_time_on_pod), value = timeOnPodValue))

            // Real wall-clock activation date from status page 5 (fetched on-demand, see
            // O5PumpPlugin.fetchActivationTimeIfNeeded) - unlike timeOnPodValue above, this
            // doesn't drift and survives app restarts, since it isn't derived from a
            // relative pod-clock counter.
            podStateManager.podActivatedAt?.let {
                add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_pod_activated_at), value = dateUtil.dateAndTimeString(it)))
            }

            val expiresAt = podStateManager.expiry
            val expiryValue = expiresAt?.let { dateUtil.dateAndTimeString(it.toEpochSecond() * 1000) } ?: PLACEHOLDER
            val expiryLevel = when {
                expiresAt != null && ZonedDateTime.now().isAfter(expiresAt)               -> StatusLevel.CRITICAL
                expiresAt != null && ZonedDateTime.now().isAfter(expiresAt.minusHours(4)) -> StatusLevel.WARNING
                else                                                                      -> StatusLevel.NORMAL
            }
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_pod_expiry_date), value = expiryValue, level = expiryLevel))

            // End of the grace period after expiry - the point the pod stops for good.
            val hardEndAt = expiresAt?.plusHours(POD_GRACE_PERIOD_HOURS)
            val hardEndValue = hardEndAt?.let { dateUtil.dateAndTimeString(it.toEpochSecond() * 1000) } ?: PLACEHOLDER
            val hardEndLevel = when {
                hardEndAt != null && ZonedDateTime.now().isAfter(hardEndAt)               -> StatusLevel.CRITICAL
                hardEndAt != null && ZonedDateTime.now().isAfter(hardEndAt.minusHours(4)) -> StatusLevel.WARNING
                else                                                                      -> StatusLevel.NORMAL
            }
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_pod_hard_end_date), value = hardEndValue, level = hardEndLevel))

            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_pod_status), value = buildPodStatusText(), level = buildPodStatusLevel()))

            val lastConnValue = podStateManager.lastStatusResponseReceived?.let {
                readableDuration(Duration.ofMillis(System.currentTimeMillis() - it))
            } ?: PLACEHOLDER
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_last_connection), value = lastConnValue))

            val (lastBolusText, lastBolusLevel) = buildLastBolus()
            lastBolusText?.let { add(PumpInfoRow(label = rh.gs(CoreUiR.string.last_bolus_label), value = it, level = lastBolusLevel)) }

            val basalText = if (podStateManager.basalProgram != null && !podStateManager.deliverySuspended) {
                ch.basalRateString(
                    rate = PumpRate(PumpType.OMNIPOD_5.determineCorrectBasalSize(podStateManager.basalProgram!!.rateAt(System.currentTimeMillis()))),
                    isAbsolute = true
                )
            } else PLACEHOLDER
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_base_basal_rate), value = basalText))

            val tempBasalText = buildTempBasalText()
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_temp_basal_rate), value = tempBasalText, visible = tempBasalText != PLACEHOLDER))

            val (reservoirText, reservoirLevel) = buildReservoir()
            add(PumpInfoRow(label = rh.gs(CoreUiR.string.reservoir_label), value = reservoirText, level = reservoirLevel))

            val totalDelivered = podStateManager.totalPulsesDelivered?.let {
                ch.insulinAmountString(PumpInsulin(it * PodConstants.POD_PULSE_BOLUS_UNITS))
            } ?: PLACEHOLDER
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_total_delivered), value = totalDelivered))

            val alertsText = podStateManager.activeAlerts?.let { alerts ->
                alerts.joinToString("\n") { t -> translatedActiveAlert(t) + (triggeredAlertTimeSuffix(t) ?: "") }
            } ?: PLACEHOLDER
            add(PumpInfoRow(label = rh.gs(CommonR.string.omnipod_common_overview_pod_active_alerts), value = alertsText))

            val errors = buildList {
                podFaultTextOrNull(rh, podStateManager.alarmType, podStateManager.podStatus)?.let { text ->
                    add(text)
                    if (podStateManager.alarmType.isFault()) {
                        faultTimeText()?.let { add(rh.gs(CommonR.string.omnipod_common_two_strings_concatenated_by_colon, rh.gs(CommonR.string.omnipod_common_pod_fault_time_label), it)) }
                    }
                }
            }
            val errorsText = if (errors.isEmpty()) PLACEHOLDER else errors.joinToString("\n")
            add(PumpInfoRow(label = rh.gs(CoreUiR.string.errors), value = errorsText, level = if (errors.isEmpty()) StatusLevel.NORMAL else StatusLevel.CRITICAL))
        }
    }

    // endregion

    // region Actions

    private fun buildPrimaryActions(): List<ScreenAction> {
        val queueEmpty = isQueueEmpty()
        val activated = podStateManager.activationProgress == ActivationProgress.COMPLETED
        val podRunning = activated && podStateManager.podStatus?.isRunning() == true

        return listOf(
            ScreenAction(
                label = rh.gs(CoreUiR.string.refresh),
                icon = Icons.Filled.Refresh,
                enabled = podStateManager.activationProgress.isAtLeast(ActivationProgress.SET_UNIQUE_ID) && queueEmpty,
                onClick = { viewModelScope.launch { commandQueue.readStatus(rh.gs(CoreUiR.string.refresh)) } }
            ),
            ScreenAction(
                label = rh.gs(CommonR.string.omnipod_common_overview_button_silence_alerts),
                icon = Icons.Filled.NotificationsOff,
                enabled = queueEmpty,
                visible = podRunning && (podStateManager.activeAlerts?.isNotEmpty() == true || commandQueue.isCustomCommandInQueue(CommandSilenceAlerts::class)),
                onClick = { runCustomCommandWithErrorDialog(CommandSilenceAlerts(), rh.gs(CommonR.string.omnipod_common_error_failed_to_silence_alerts)) }
            ),
            ScreenAction(
                label = rh.gs(CommonR.string.omnipod_common_overview_button_resume_delivery),
                icon = Icons.Filled.PlayArrow,
                enabled = queueEmpty,
                visible = podRunning && (podStateManager.deliverySuspended || commandQueue.isCustomCommandInQueue(CommandResumeDelivery::class)),
                onClick = { runCustomCommandWithErrorDialog(CommandResumeDelivery(), rh.gs(CommonR.string.omnipod_common_error_failed_to_resume_delivery)) }
            ),
            ScreenAction(
                label = rh.gs(CommonR.string.omnipod_common_overview_button_suspend_delivery),
                icon = Icons.Filled.Pause,
                enabled = queueEmpty,
                // Unlike Dash (whose CommandSuspendDelivery handler is unimplemented dead code -
                // its button is force-hidden), O5's handler actually suspends delivery, so the
                // button is shown whenever there's something to suspend.
                visible = podRunning && !podStateManager.deliverySuspended,
                onClick = { runCustomCommandWithErrorDialog(CommandSuspendDelivery(), rh.gs(CommonR.string.omnipod_common_error_failed_to_suspend_delivery)) }
            ),
            ScreenAction(
                label = rh.gs(CommonR.string.omnipod_common_overview_button_set_time),
                icon = Icons.Filled.Schedule,
                enabled = !podStateManager.deliverySuspended && queueEmpty,
                visible = false, // O5 has no timezone-sync tracking to know when this is needed
                onClick = { runCustomCommandWithErrorDialog(CommandHandleTimeChange(true), rh.gs(CommonR.string.omnipod_common_error_failed_to_set_time)) }
            )
        )
    }

    private fun buildManagementActions(): List<ScreenAction> {
        val activated = podStateManager.activationProgress == ActivationProgress.COMPLETED
        val activationCannotFinish = podStateManager.alarmType.isFault() || podStateManager.podStatus == PodStatus.ALARM ||
            podStateManager.isPodActivationTimeExceeded

        return listOf(
            ScreenAction(
                label = rh.gs(CommonR.string.omnipod_common_pod_management_button_activate_pod),
                icon = Icons.Filled.PlayArrow,
                visible = !activated && !activationCannotFinish,
                onClick = { onActivatePodClicked() }
            ),
            ScreenAction(
                label = rh.gs(CommonR.string.omnipod_common_pod_management_button_deactivate_pod),
                icon = Icons.Filled.Pause,
                visible = activated || activationCannotFinish,
                enabled = podStateManager.bluetoothAddress != null || podStateManager.ltk != null,
                onClick = { _events.tryEmit(OmnipodOverviewEvent.StartDeactivation) }
            ),
            ScreenAction(
                label = rh.gs(CommonR.string.omnipod_common_pod_management_button_play_test_beep),
                icon = Icons.AutoMirrored.Filled.VolumeUp,
                enabled = podStateManager.activationProgress.isAtLeast(ActivationProgress.PHASE_1_COMPLETED) && !commandQueue.isCustomCommandInQueue(CommandPlayTestBeep::class),
                visible = podStateManager.activationProgress.isAtLeast(ActivationProgress.PHASE_1_COMPLETED),
                onClick = { runCustomCommandWithErrorDialog(CommandPlayTestBeep(), rh.gs(CommonR.string.omnipod_common_error_failed_to_play_test_beep)) }
            ),
            ScreenAction(
                label = rh.gs(CommonR.string.omnipod_common_pod_management_button_discard_pod),
                icon = Icons.Filled.Delete,
                visible = podStateManager.podId != null && podStateManager.activationProgress.isBefore(ActivationProgress.SET_UNIQUE_ID),
                onClick = { onDiscardPodClicked() }
            )
        )
    }

    // endregion

    // region Action handlers

    private fun onActivatePodClicked() {
        viewModelScope.launch {
            _events.tryEmit(OmnipodOverviewEvent.StartActivation(activationType()))
        }
    }

    private fun activationType(): ActivationType =
        if (podStateManager.activationProgress.isAtLeast(ActivationProgress.PRIME_COMPLETED)) ActivationType.SHORT else ActivationType.LONG

    fun patchChangeEvent(): OmnipodOverviewEvent {
        val paired = podStateManager.bluetoothAddress != null || podStateManager.ltk != null
        val status = podStateManager.podStatus
        val activationFailed = podStateManager.alarmType.isFault() || status == PodStatus.ALARM || status?.isActivationTimeExceeded() == true
        return if (podStateManager.activationProgress == ActivationProgress.COMPLETED || (paired && activationFailed)) {
            OmnipodOverviewEvent.StartDeactivation
        } else {
            OmnipodOverviewEvent.StartActivation(activationType())
        }
    }

    private fun onDiscardPodClicked() {
        _events.tryEmit(
            OmnipodOverviewEvent.ConfirmDiscardPod(
                rh.gs(CommonR.string.omnipod_common_pod_management_button_discard_pod),
                rh.gs(CommonR.string.omnipod_common_pod_management_discard_pod_confirmation)
            )
        )
    }

    fun confirmDiscardPod() {
        podStateManager.reset()
    }

    // endregion

    // region Helpers

    private fun buildPodStatusText(): String =
        when {
            podStateManager.activationProgress == ActivationProgress.NOT_STARTED       -> rh.gs(CommonR.string.omnipod_common_pod_status_no_active_pod)
            podStateManager.activationProgress != ActivationProgress.COMPLETED         ->
                if (podStateManager.activationProgress.isBefore(ActivationProgress.SET_UNIQUE_ID)) {
                    rh.gs(CommonR.string.omnipod_common_pod_status_waiting_for_activation)
                } else if (podStateManager.activationProgress.isBefore(ActivationProgress.PRIME_COMPLETED)) {
                    rh.gs(CommonR.string.omnipod_common_pod_status_waiting_for_activation)
                } else {
                    rh.gs(CommonR.string.omnipod_common_pod_status_waiting_for_cannula_insertion)
                }

            podStateManager.podStatus?.isRunning() == true                             ->
                if (podStateManager.deliverySuspended) rh.gs(CommonR.string.omnipod_common_pod_status_suspended)
                else rh.gs(CommonR.string.omnipod_common_pod_status_running)

            else                                                                       -> podStateManager.podStatus.toString()
        }

    private fun buildPodStatusLevel(): StatusLevel = when {
        podStateManager.activationProgress != ActivationProgress.COMPLETED ||
            podStateManager.alarmType.isFault() || podStateManager.deliverySuspended -> StatusLevel.CRITICAL
        podStateManager.pendingDoseCommand != null                                 -> StatusLevel.WARNING
        else                                                                       -> StatusLevel.NORMAL
    }

    private fun buildLastBolus(): Pair<String?, StatusLevel> {
        val pending = podStateManager.pendingDoseCommand
        if (pending != null && pending.type == O5PodStateManager.PendingDoseType.BOLUS) {
            val requested = pending.requestedUnits ?: return null to StatusLevel.NORMAL
            var text = ch.insulinAmountAgoString(PumpInsulin(PumpType.OMNIPOD_5.determineCorrectBolusSize(requested)), pending.startedAt)
            text += " (${rh.gs(CommonR.string.omnipod_common_uncertain)})"
            return text to StatusLevel.CRITICAL
        }
        // lastUserBolusStartTime: a basal drift correction must not be shown as the user's last bolus.
        val startTime = podStateManager.lastUserBolusStartTime ?: return null to StatusLevel.NORMAL
        val bolusSize = podStateManager.lastBolusDeliveredUnits ?: podStateManager.lastBolusRequestedUnits ?: return null to StatusLevel.NORMAL
        val text = ch.insulinAmountAgoString(PumpInsulin(PumpType.OMNIPOD_5.determineCorrectBolusSize(bolusSize)), startTime)
        val level = if (podStateManager.lastBolusDeliveredUnits == null) StatusLevel.WARNING else StatusLevel.NORMAL
        return text to level
    }

    private fun buildTempBasalText(): String {
        val startTime = podStateManager.activeTempBasalStartTime
        val rate = podStateManager.activeTempBasalRate
        val duration = podStateManager.activeTempBasalDurationMinutes
        if (podStateManager.deliveryStatus?.tempBasalActive() == true && startTime != null && rate != null && duration != null) {
            return ch.basalTbrString(rate = PumpRate(rate), startTime = startTime, durationInMin = duration.toInt())
        }
        return PLACEHOLDER
    }

    private fun buildReservoir(): Pair<String, StatusLevel> {
        val reservoirLevel = podStateManager.reservoirPulsesRemaining?.let { PumpInsulin(it * PodConstants.POD_PULSE_BOLUS_UNITS) }
        return reservoirLevel?.let {
            val lowThreshold = PodConstants.DEFAULT_MAX_RESERVOIR_ALERT_THRESHOLD.toDouble()
            val text = ch.insulinAmountString(it)
            val level = if (ch.fromPump(it) < lowThreshold) StatusLevel.CRITICAL else StatusLevel.NORMAL
            text to level
        } ?: (rh.gs(CoreUiR.string.overview_reservoir_concentration_value_over, ch.insulinAmountString(PumpInsulin(50.0))) to StatusLevel.NORMAL)
    }

    private fun translatedActiveAlert(alert: AlertType): String {
        val id = when (alert) {
            AlertType.LOW_RESERVOIR       -> CommonR.string.omnipod_common_alert_low_reservoir
            AlertType.EXPIRATION          -> CommonR.string.omnipod_common_alert_expiration_advisory
            AlertType.EXPIRATION_IMMINENT -> CommonR.string.omnipod_common_alert_expiration
            AlertType.USER_SET_EXPIRATION -> CommonR.string.omnipod_common_alert_expiration_advisory
            AlertType.AUTO_OFF            -> CommonR.string.omnipod_common_alert_shutdown_imminent
            AlertType.SUSPEND_IN_PROGRESS -> CommonR.string.omnipod_common_alert_delivery_suspended
            AlertType.SUSPEND_ENDED       -> CommonR.string.omnipod_common_alert_delivery_suspended
            else                          -> CommonR.string.omnipod_common_alert_unknown_alert
        }
        return rh.gs(id)
    }

    /** " (triggered <duration> ago)"-style suffix for [alert], if page 1 has reported a
     *  trigger time for it - null otherwise (never triggered, or page 1 not fetched). */
    private fun triggeredAlertTimeSuffix(alert: AlertType): String? {
        val triggered = podStateManager.triggeredAlertTimes?.get(alert) ?: return null
        val minutesSince = podStateManager.minutesSinceActivation ?: return null
        val elapsed = (minutesSince - triggered).coerceAtLeast(0)
        return " (${readableDuration(Duration.ofMinutes(elapsed.toLong()))})"
    }

    /** Elapsed-since-fault text derived from [O5PodStateManager.alarmTime] (a
     *  pod-clock-relative minutes value, same convention as [O5PodStateManager
     *  .minutesSinceActivation]) - null until a status read has populated both. */
    private fun faultTimeText(): String? {
        val alarmTime = podStateManager.alarmTime ?: return null
        val minutesSince = podStateManager.minutesSinceActivation ?: return null
        val elapsed = (minutesSince - alarmTime).coerceAtLeast(0)
        return readableDuration(Duration.ofMinutes(elapsed.toLong()))
    }

    private fun readableDuration(duration: Duration): String {
        val hours = duration.toHours().toInt()
        val minutes = duration.toMinutes().toInt()
        val seconds = duration.seconds
        return when {
            seconds < 10           -> rh.gs(CommonR.string.omnipod_common_moments_ago)
            seconds < 60           -> rh.gs(CommonR.string.omnipod_common_less_than_a_minute_ago)
            seconds < 60 * 60      -> rh.gs(CommonR.string.omnipod_common_time_ago, rh.gq(CommonR.plurals.omnipod_common_minutes, minutes, minutes))

            seconds < 24 * 60 * 60 -> {
                val minutesLeft = minutes % 60
                if (minutesLeft > 0)
                    rh.gs(CommonR.string.omnipod_common_time_ago, rh.gs(CommonR.string.omnipod_common_composite_time, rh.gq(CommonR.plurals.omnipod_common_hours, hours, hours), rh.gq(CommonR.plurals.omnipod_common_minutes, minutesLeft, minutesLeft)))
                else
                    rh.gs(CommonR.string.omnipod_common_time_ago, rh.gq(CommonR.plurals.omnipod_common_hours, hours, hours))
            }

            else                   -> {
                val days = hours / 24
                val hoursLeft = hours % 24
                if (hoursLeft > 0)
                    rh.gs(CommonR.string.omnipod_common_time_ago, rh.gs(CommonR.string.omnipod_common_composite_time, rh.gq(CommonR.plurals.omnipod_common_days, days, days), rh.gq(CommonR.plurals.omnipod_common_hours, hoursLeft, hoursLeft)))
                else
                    rh.gs(CommonR.string.omnipod_common_time_ago, rh.gq(CommonR.plurals.omnipod_common_days, days, days))
            }
        }
    }

    private fun isQueueEmpty(): Boolean = commandQueue.size() == 0 && commandQueue.performing() == null

    // endregion

    private fun runCustomCommandWithErrorDialog(customCommand: CustomCommand, errorMessagePrefix: String) {
        viewModelScope.launch {
            val result = commandQueue.customCommand(customCommand)
            if (!result.success) {
                _events.tryEmit(
                    OmnipodOverviewEvent.ShowErrorDialog(
                        rh.gs(CoreUiR.string.warning),
                        rh.gs(CommonR.string.omnipod_common_two_strings_concatenated_by_colon, errorMessagePrefix, result.comment)
                    )
                )
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        scope.cancel()
    }
}
