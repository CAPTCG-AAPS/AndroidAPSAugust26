package app.aaps.pump.omnipod.dash

import app.aaps.pump.omnipod.common.bledriver.comm.session.ResponseUtil
import app.aaps.pump.omnipod.common.bledriver.pod.command.DeactivateCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.GetStatusCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.ProgramAlertsCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.ProgramBolusCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.SilenceAlertsCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.base.Command
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlarmType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlertConfiguration
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlertTrigger
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlertType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.BeepRepetitionType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.BeepType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.DeliveryStatus
import app.aaps.pump.omnipod.common.bledriver.pod.definition.PodStatus
import app.aaps.pump.omnipod.common.bledriver.pod.definition.ProgramReminder
import app.aaps.pump.omnipod.common.bledriver.pod.response.AlarmStatusResponse
import app.aaps.pump.omnipod.common.bledriver.pod.response.DefaultStatusResponse
import app.aaps.pump.omnipod.common.bledriver.pod.response.Response
import app.aaps.pump.omnipod.common.bledriver.pod.response.ResponseType
import com.google.common.truth.Truth.assertThat
import java.nio.ByteBuffer
import java.util.EnumSet
import org.junit.jupiter.api.Test

/** End-of-life scenarios adapted from Nightscout's Dash emulator in 79320f2e18. */
class DashEndOfLifeEmulatorTest {

    @Test
    fun `the pod delivers 80 pulses after reporting zero and timestamps the fault at depletion`() {
        val pod = RunningDashPod(reservoirPulses = 20, pulseInterval = 18_000)

        val zero = pod.replyAt(20 * 18_000L, status()) as DefaultStatusResponse
        assertThat(zero.reservoirPulsesRemaining.toInt()).isEqualTo(0)
        assertThat(zero.deliveryStatus).isEqualTo(DeliveryStatus.BASAL_ACTIVE)
        assertThat(zero.podStatus).isEqualTo(PodStatus.RUNNING_BELOW_MIN_VOLUME)

        val lastRunning = pod.replyAt(30 * MINUTE - 1, status()) as DefaultStatusResponse
        assertThat(lastRunning.totalPulsesDelivered.toInt()).isEqualTo(99)

        val fault = pod.replyAt(45 * MINUTE, status()) as AlarmStatusResponse
        assertThat(fault.alarmType).isEqualTo(AlarmType.ALARM_EMPTY_RESERVOIR)
        assertThat(fault.deliveryStatus).isEqualTo(DeliveryStatus.SUSPENDED)
        assertThat(fault.podStatusWhenAlarmOccurred).isEqualTo(PodStatus.RUNNING_BELOW_MIN_VOLUME)
        assertThat(fault.totalPulsesDelivered.toInt()).isEqualTo(100)
        assertThat(fault.reservoirPulsesRemaining.toInt()).isEqualTo(0)
        assertThat(fault.alarmTime.toInt()).isEqualTo(30)
        assertThat(fault.minutesSinceActivation.toInt()).isEqualTo(45)
    }

    @Test
    fun `expiration timers start at programming and the timed alert clears by itself`() {
        val pod = RunningDashPod()
        pod.replyAt(3 * MINUTE, expiryAlerts(reminder = 4076, expiration = 4316, duration = 420, imminent = 4736))

        fun alertsAt(minute: Int) = (pod.replyAt(minute * MINUTE, status()) as DefaultStatusResponse).activeAlerts

        assertThat(alertsAt(4078)).isEmpty()
        assertThat(alertsAt(4079)).containsExactly(AlertType.USER_SET_EXPIRATION)
        pod.replyAt(4079 * MINUTE, silenceReminder())
        assertThat(alertsAt(4318)).isEmpty()
        assertThat(alertsAt(4319)).containsExactly(AlertType.EXPIRATION)
        assertThat(alertsAt(4738)).containsExactly(AlertType.EXPIRATION)
        assertThat(alertsAt(4739)).containsExactly(AlertType.EXPIRATION_IMMINENT)
        assertThat(alertsAt(4784)).containsExactly(AlertType.EXPIRATION_IMMINENT)
    }

    @Test
    fun `a depleted pod refuses a bolus and returns its fault when deactivation succeeds`() {
        val pod = RunningDashPod(reservoirPulses = 20, pulseInterval = 18_000)
        pod.replyAt(0, expiryAlerts(reminder = 15, expiration = 35, duration = 10, imminent = 50))
        pod.replyAt(20 * MINUTE, silenceReminder())

        val bolus = ProgramBolusCommand.Builder().setUniqueId(POD_ID).setSequenceNumber(13).setNonce(NONCE)
            .setNumberOfUnits(0.5).setDelayBetweenPulsesInEighthSeconds(16)
            .setProgramReminder(ProgramReminder(atStart = false, atEnd = false, atInterval = 0)).build()
        val refused = pod.replyAt(45 * MINUTE, bolus) as AlarmStatusResponse
        assertThat(refused.podStatus).isEqualTo(PodStatus.ALARM)
        assertThat(refused.alarmType).isEqualTo(AlarmType.ALARM_EMPTY_RESERVOIR)
        assertThat(refused.sequenceNumberOfLastProgrammingCommand.toInt()).isEqualTo(2)
        assertThat(refused.totalPulsesDelivered.toInt()).isEqualTo(100)
        assertThat(refused.bolusPulsesRemaining.toInt()).isEqualTo(0)
        assertThat(refused.activeAlerts).isEmpty()

        val deactivate = DeactivateCommand.Builder().setUniqueId(POD_ID).setSequenceNumber(14).setNonce(NONCE).build()
        val removed = pod.replyAt(49 * MINUTE, deactivate) as AlarmStatusResponse
        assertThat(removed.podStatus).isEqualTo(PodStatus.DEACTIVATED)
        assertThat(removed.deliveryStatus).isEqualTo(DeliveryStatus.SUSPENDED)
        assertThat(removed.alarmType).isEqualTo(refused.alarmType)
        assertThat(removed.alarmTime).isEqualTo(refused.alarmTime)
        assertThat(removed.totalPulsesDelivered).isEqualTo(refused.totalPulsesDelivered)
        assertThat(removed.sequenceNumberOfLastProgrammingCommand.toInt()).isEqualTo(14)
        assertThat(pod.replyAt(50 * MINUTE, status())).isNull()
    }

    private fun status() = GetStatusCommand.Builder().setUniqueId(POD_ID).setSequenceNumber(3)
        .setStatusResponseType(ResponseType.StatusResponseType.DEFAULT_STATUS_RESPONSE).build()

    private fun expiryAlerts(reminder: Short, expiration: Short, duration: Short, imminent: Short): Command {
        fun alert(type: AlertType, trigger: Short, duration: Short) = AlertConfiguration(
            type, true, duration, false, AlertTrigger.TimerTrigger(trigger),
            BeepType.FOUR_TIMES_BIP_BEEP, BeepRepetitionType.XXX3
        )
        return ProgramAlertsCommand.Builder().setUniqueId(POD_ID).setSequenceNumber(1).setNonce(NONCE)
            .setAlertConfigurations(
                listOf(
                    alert(AlertType.USER_SET_EXPIRATION, reminder, 0),
                    alert(AlertType.EXPIRATION, expiration, duration),
                    alert(AlertType.EXPIRATION_IMMINENT, imminent, 0)
                )
            ).build()
    }

    private fun silenceReminder() = SilenceAlertsCommand.Builder().setUniqueId(POD_ID).setSequenceNumber(2).setNonce(NONCE)
        .setAlertTypes(EnumSet.of(AlertType.USER_SET_EXPIRATION)).build()

    /** Models an already activated pod and only the commands used by these scenarios. Time is relative to activation. */
    private class RunningDashPod(
        private val reservoirPulses: Int = 4_000,
        private val pulseInterval: Long = 360_000
    ) {

        private data class Timer(val starts: Long, val ends: Long?)

        private val timers = mutableMapOf<Int, Timer>()
        private var silenced = 0
        private var programmingSequence = 0
        private var deactivated = false
        private var lastRequest = 0L
        private val depletionTime = (reservoirPulses + 80) * pulseInterval

        fun replyAt(time: Long, command: Command): Response? {
            require(time >= lastRequest)
            lastRequest = time
            if (deactivated) return null

            val faulted = time >= depletionTime
            when {
                command is DeactivateCommand && faulted -> {
                    programmingSequence = command.sequenceNumber.toInt()
                    deactivated = true
                }
                faulted -> require(command is GetStatusCommand || command is ProgramBolusCommand)
                command is ProgramAlertsCommand -> {
                    programTimers(command, time)
                    programmingSequence = command.sequenceNumber.toInt()
                }
                command is SilenceAlertsCommand -> {
                    silenced = silenced or (command.encoded[12].toInt() and 0xff)
                    programmingSequence = command.sequenceNumber.toInt()
                }
                else -> require(command is GetStatusCommand)
            }

            val deliveryTime = minOf(time, depletionTime)
            val total = (deliveryTime / pulseInterval).toInt()
            val reservoir = (reservoirPulses - total).coerceIn(0, 1023)
            val minute = (time / MINUTE).toInt()
            val alerts = timers.entries.fold(0) { bits, (slot, timer) ->
                if (deliveryTime >= timer.starts && (timer.ends == null || deliveryTime < timer.ends)) bits or (1 shl slot) else bits
            } and silenced.inv()

            val bytes = if (faulted) {
                ByteBuffer.allocate(24)
                    .put(0x02).put(22).put(0x02) // Additional status, alarm page.
                    .put(if (deactivated) PodStatus.DEACTIVATED.value else PodStatus.ALARM.value)
                    .put(DeliveryStatus.SUSPENDED.value)
                    .putShort(0).put(programmingSequence.toByte()).putShort(total.toShort())
                    .put(AlarmType.ALARM_EMPTY_RESERVOIR.code.toByte()).putShort((depletionTime / MINUTE).toShort())
                    .putShort(0).putShort(minute.toShort()).put(alerts.toByte())
                    .put(0).put(PodStatus.RUNNING_BELOW_MIN_VOLUME.value)
                    .array()
            } else {
                val status = if (reservoir == 1023) PodStatus.RUNNING_ABOVE_MIN_VOLUME else PodStatus.RUNNING_BELOW_MIN_VOLUME
                ByteBuffer.allocate(10)
                    .put(0x1d).put(((DeliveryStatus.BASAL_ACTIVE.value.toInt() shl 4) or status.value.toInt()).toByte())
                    .putInt((total shl 15) or (programmingSequence shl 11))
                    .putInt((alerts shl 23) or (minute shl 10) or reservoir)
                    .array()
            }
            return ResponseUtil.parseResponse(bytes)
        }

        private fun programTimers(command: ProgramAlertsCommand, time: Long) {
            val bytes = command.encodedWithoutHeaderAndCRC32
            // Skip the command type, length, and nonce. Each expiry alert is a six-byte slot.
            for (offset in 6 until bytes.size step 6) {
                val flags = bytes[offset].toInt() and 0xff
                val slot = flags shr 4
                val duration = ((flags and 1) shl 8) or (bytes[offset + 1].toInt() and 0xff)
                val trigger = ((bytes[offset + 2].toInt() and 0xff) shl 8) or (bytes[offset + 3].toInt() and 0xff)
                val starts = time + trigger * MINUTE
                timers[slot] = Timer(starts, if (duration == 0) null else starts + duration * MINUTE)
                silenced = silenced and (1 shl slot).inv()
            }
        }
    }

    private companion object {
        const val MINUTE = 60_000L
        const val POD_ID = 0x02420001
        const val NONCE = 1229869870
    }
}
